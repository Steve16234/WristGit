package dev.wristgit

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** The public certificate pin identifies the user's TLS relay; the access token is separate from GitHub login. */
internal class RelayConfig private constructor(
    val host: String,
    val port: Int,
    val fingerprint: String,
    val token: String
) {
    val address: String get() = if (':' in host) "[$host]:$port" else "$host:$port"
    fun sameDestination(other: RelayConfig) =
        host == other.host && port == other.port && fingerprint == other.fingerprint
    fun matches(other: RelayConfig) = sameDestination(other) && token == other.token

    override fun toString() = "RelayConfig($address, pin=$fingerprint, token=redacted)"

    companion object {
        fun parse(address: String, pin: String, token: String): RelayConfig {
            val raw = address.trim()
            val uri = try { URI(if (raw.contains("://")) raw else "https://$raw") }
                catch (_: Exception) { throw IllegalArgumentException(str(R.string.s_0542)) }
            val host = uri.host?.removePrefix("[")?.removeSuffix("]")?.lowercase(Locale.ROOT)
            require(uri.scheme.equals("https", ignoreCase = true) && host != null &&
                uri.port in 1..65535 && uri.rawUserInfo == null &&
                uri.rawPath.orEmpty() in setOf("", "/") && uri.rawQuery == null && uri.rawFragment == null) {
                str(R.string.s_0543)
            }
            val fingerprint = pin.trim().replace(":", "").lowercase(Locale.ROOT)
            require(fingerprint.matches(Regex("[0-9a-f]{64}"))) { str(R.string.s_0544) }
            val value = token.trim().lowercase(Locale.ROOT)
            require(value.matches(Regex("[0-9a-fA-F]{64}"))) { str(R.string.s_0545) }
            return RelayConfig(host, uri.port, fingerprint, value)
        }
    }
}

internal enum class RelaySource(val key: String, val label: String) {
    BUILT_IN("builtin", str(R.string.s_0546)),
    CUSTOM("custom", str(R.string.s_0547));

    companion object {
        fun fromStored(value: String?, hasCustom: Boolean): RelaySource = when (value) {
            BUILT_IN.key -> BUILT_IN
            CUSTOM.key -> CUSTOM
            else -> if (hasCustom) CUSTOM else BUILT_IN
        }
    }
}

private val resultStorage = Regex("productionresultssa[0-9]{1,5}[.]blob[.]core[.]windows[.]net")
internal fun isLogHost(host: String) = when (host) {
    "objects.githubusercontent.com", "results-receiver.actions.githubusercontent.com",
    "pipelines.actions.githubusercontent.com" -> true
    else -> resultStorage.matches(host)
}

/** GitHub content hosts used for avatars, images, release assets, source archives and raw files. */
private val contentHosts = setOf(
    "avatars.githubusercontent.com", "release-assets.githubusercontent.com",
    "raw.githubusercontent.com", "codeload.github.com",
    "user-images.githubusercontent.com", "private-user-images.githubusercontent.com",
    "camo.githubusercontent.com", "media.githubusercontent.com"
)
internal fun isContentHost(host: String) = host in contentHosts

internal fun relayHostAllowed(host: String) =
    host == "api.github.com" || host == "github.com" || isLogHost(host) || isContentHost(host)

/** Public download URLs that may be fetched directly or through the relay. */
internal fun downloadUrlAllowed(url: String): Boolean {
    val uri = runCatching { URI(url) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || uri.fragment != null) return false
    if (uri.port != -1 && uri.port != 443) return false
    val host = uri.host?.lowercase() ?: return false
    return host == "api.github.com" || host == "github.com" || host == "release-assets.githubusercontent.com" ||
        host == "raw.githubusercontent.com" || host == "codeload.github.com" || isLogHost(host)
}

internal data class RelayState(val enabled: Boolean = false, val config: RelayConfig? = null) {
    fun open(url: URL): RoutedConnection = open(url, if (enabled) Route.RELAY else Route.DIRECT)

    fun open(url: URL, route: Route): RoutedConnection {
        require(url.protocol == "https" && relayHostAllowed(url.host) && url.port in setOf(-1, 443))
        if (route == Route.DIRECT) return RoutedConnection(url.openConnection() as HttpURLConnection)
        val selected = config ?: throw IOException(str(R.string.s_0548))
        val proxy = RelayProxy.forConfig(selected)
        val startedAt = proxy.mark()
        val connection = url.openConnection(proxy.proxy) as HttpURLConnection
        return RoutedConnection(connection) { proxy.failureSince(url.host, startedAt) }
    }
}

internal class RoutedConnection(
    val connection: HttpURLConnection,
    private val failure: (() -> String?)? = null
) : Closeable {
    val relayFailure get() = failure?.invoke()

    /** Leave the fully read connection in the HTTP client pool so the tunnel is reused. */
    fun release() = Unit

    override fun close() {
        runCatching { connection.disconnect() }
    }
}

/** Read one HTTP header block, without consuming any following TLS handshake bytes. */
internal fun readTunnelHeader(input: InputStream, max: Int = 8192): String {
    val buffer = java.io.ByteArrayOutputStream()
    var matched = 0
    val end = byteArrayOf(13, 10, 13, 10)
    while (buffer.size() < max) {
        val value = input.read()
        if (value < 0) throw IOException(str(R.string.s_0549))
        buffer.write(value)
        matched = if (value.toByte() == end[matched]) matched + 1 else if (value == 13) 1 else 0
        if (matched == end.size) return buffer.toString("US-ASCII")
    }
    throw IOException(str(R.string.s_0550))
}

internal fun validConnect(header: String, host: String) =
    relayHostAllowed(host) && header.lineSequence().firstOrNull()?.trimEnd('\r')
        ?.matches(Regex("CONNECT ${Regex.escape(host)}:443 HTTP/1\\.[01]")) == true

internal fun relayResponseCode(header: String): Int? =
    Regex("HTTP/1\\.[01] ([0-9]{3})(?: .*)?").matchEntire(
        header.lineSequence().firstOrNull()?.trimEnd('\r').orEmpty()
    )?.groupValues?.get(1)?.toIntOrNull()

private fun pinnedTrust(config: RelayConfig) = object : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw CertificateException(str(R.string.s_0551))
    }
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val cert = chain.firstOrNull() ?: throw CertificateException(str(R.string.s_0552))
        cert.checkValidity()
        val actual = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        val expected = config.fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!MessageDigest.isEqual(actual, expected)) throw CertificateException(str(R.string.s_0553))
    }
}

private const val RELAY_CONNECT_TIMEOUT = 9000
private const val RELAY_HANDSHAKE_TIMEOUT = 12000
private const val TUNNEL_IDLE_TIMEOUT = 30000

/** Opens a pinned-TLS tunnel to the relay for [host]; the caller closes the returned socket. */
private fun openRelayTunnel(config: RelayConfig, host: String, track: (Socket) -> Unit = {}): SSLSocket {
    val raw = Socket()
    try {
        track(raw)
        raw.connect(InetSocketAddress(config.host, config.port), RELAY_CONNECT_TIMEOUT)
        raw.soTimeout = RELAY_HANDSHAKE_TIMEOUT
        val ssl = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(pinnedTrust(config)), SecureRandom())
        }.socketFactory.createSocket(raw, config.host, config.port, true) as SSLSocket
        track(ssl)
        // Keep only TLS 1.2+ when the platform exposes it; an empty list would fail the handshake.
        val protocols = ssl.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }
        if (protocols.isNotEmpty()) ssl.enabledProtocols = protocols.toTypedArray()
        ssl.startHandshake()
        val request = "CONNECT $host:443 HTTP/1.1\r\nHost: $host:443\r\n" +
            "Proxy-Authorization: Bearer ${config.token}\r\n\r\n"
        ssl.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
        when (relayResponseCode(readTunnelHeader(ssl.getInputStream()))) {
            200 -> return ssl
            407 -> throw IOException(str(R.string.s_0554))
            403 -> throw IOException(if (isLogHost(host) || isContentHost(host)) str(R.string.s_0555)
                else str(R.string.s_0556))
            else -> throw IOException(str(R.string.s_0557))
        }
    } catch (e: Exception) {
        runCatching { raw.close() }
        throw e
    }
}

private fun relayFailureMessage(e: Exception): String = when (e) {
    is javax.net.ssl.SSLException -> str(R.string.s_0558)
    is java.net.SocketTimeoutException -> str(R.string.s_0559)
    else -> e.message?.takeIf { it.startsWith(str(R.string.s_0560)) }
        ?: str(R.string.s_0561)
}

/**
 * A one-request, loopback-only CONNECT bridge. The outbound proxy handshake is protected
 * by pinned TLS. Once connected, Android performs its own ordinary TLS handshake directly
 * with GitHub through the opaque tunnel, retaining normal hostname/CA verification.
 */
internal class RelayBridge(private val config: RelayConfig, private val host: String) : Closeable {
    private val listener = ServerSocket().apply {
        bind(InetSocketAddress("127.0.0.1", 0), 1)
        soTimeout = 15000
    }
    private val closed = AtomicBoolean(false)
    @Volatile private var client: Socket? = null
    @Volatile private var remote: Socket? = null
    @Volatile var failure: String? = null
        private set

    val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", listener.localPort))

    init {
        require(relayHostAllowed(host))
        Thread({ serve() }, "wristgit-relay").apply { isDaemon = true }.start()
    }

    private fun serve() {
        var established = false
        try {
            val local = listener.accept()
            client = local
            listener.close()
            if (closed.get()) { local.close(); return }
            local.soTimeout = 15000
            val header = readTunnelHeader(local.getInputStream())
            if (!validConnect(header, host)) throw IOException(str(R.string.s_0562))
            val ssl = openRelayTunnel(config, host) { remote = it }
            if (closed.get()) { ssl.close(); return }
            local.getOutputStream().apply {
                write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
            established = true
            local.soTimeout = 0
            ssl.soTimeout = TUNNEL_IDLE_TIMEOUT
            Thread({
                try { pipe(local.getInputStream(), ssl.getOutputStream()) } catch (_: IOException) { }
                finally { close() }
            }, "wristgit-relay-upload").apply { isDaemon = true }.start()
            pipe(ssl.getInputStream(), local.getOutputStream())
        } catch (e: Exception) {
            if (!established && !closed.get()) {
                failure = relayFailureMessage(e)
                runCatching {
                    client?.getOutputStream()?.apply {
                        write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                }
            }
        } finally {
            close()
        }
    }

    private fun pipe(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(8192)
        while (!closed.get()) {
            val count = input.read(buffer)
            if (count < 0) return
            output.write(buffer, 0, count)
            output.flush()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        runCatching { client?.close() }
        runCatching { remote?.close() }
    }
}

/**
 * Loopback HTTP CONNECT proxy shared by every request. Each accepted local connection gets
 * its own pinned-TLS relay tunnel; because the HTTP client keeps successful connections alive,
 * later requests to the same host reuse that tunnel and GitHub's TLS session instead of
 * repeating three handshakes. Tunnels are never shared between independent local connections.
 */
internal class RelayProxy private constructor(private val config: RelayConfig) : Closeable {
    private class Failure(val at: Long, val message: String)

    private val listener = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0), 50) }
    private val closed = AtomicBoolean(false)
    private val active = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Socket, Boolean>())
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Failure>()

    val proxy: Proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", listener.localPort))

    init {
        Thread({ acceptLoop() }, "wristgit-relay-proxy").apply { isDaemon = true }.start()
    }

    private fun now() = System.nanoTime() / 1_000_000L

    /** Marks the start of a request so failures from earlier attempts are not attributed to it. */
    fun mark(): Long = now()

    fun failureSince(host: String, startedAt: Long): String? {
        val failure = failures[host] ?: return null
        return if (failure.at >= startedAt) failure.message else null
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val local = try { listener.accept() } catch (_: IOException) { return }
            if (closed.get()) { runCatching { local.close() }; return }
            Thread({ serve(local) }, "wristgit-relay-tunnel").apply { isDaemon = true }.start()
        }
    }

    private fun serve(local: Socket) {
        active += local
        var upstream: SSLSocket? = null
        var tracked: Socket? = null
        var established = false
        var host = ""
        try {
            local.soTimeout = 15000
            val header = readTunnelHeader(local.getInputStream())
            val firstLine = header.lineSequence().firstOrNull()?.trimEnd('\r').orEmpty()
            host = firstLine.split(' ').getOrNull(1)?.substringBefore(':').orEmpty()
            if (!validConnect(header, host)) throw IOException(str(R.string.s_0562))
            val ssl = openRelayTunnel(config, host) { socket ->
                tracked?.let { active -= it }
                active += socket
                tracked = socket
            }
            upstream = ssl
            if (closed.get()) return
            local.getOutputStream().apply {
                write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
            established = true
            local.soTimeout = 0
            ssl.soTimeout = TUNNEL_IDLE_TIMEOUT
            Thread({
                try { pipe(local.getInputStream(), ssl.getOutputStream()) } catch (_: IOException) { }
                finally { closeQuietly(local, ssl) }
            }, "wristgit-relay-upload").apply { isDaemon = true }.start()
            try { pipe(ssl.getInputStream(), local.getOutputStream()) } catch (_: IOException) { }
        } catch (e: Exception) {
            if (!established) {
                if (host.isNotEmpty()) failures[host] = Failure(now(), relayFailureMessage(e))
                runCatching {
                    local.getOutputStream().apply {
                        write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                }
            }
        } finally {
            closeQuietly(local, upstream)
            active -= local
            tracked?.let { active -= it }
            upstream?.let { active -= it }
        }
    }

    private fun pipe(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(8192)
        while (!closed.get()) {
            val count = input.read(buffer)
            if (count < 0) return
            output.write(buffer, 0, count)
            output.flush()
        }
    }

    private fun closeQuietly(vararg sockets: Socket?) {
        for (socket in sockets) runCatching { socket?.close() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        for (socket in active.toList()) runCatching { socket.close() }
        active.clear()
    }

    companion object {
        @Volatile private var current: RelayProxy? = null

        fun forConfig(config: RelayConfig): RelayProxy {
            current?.let { if (it.config.matches(config)) return it }
            synchronized(this) {
                current?.let { if (it.config.matches(config)) return it }
                current?.close()
                return RelayProxy(config).also { current = it }
            }
        }

        fun shutdown() {
            synchronized(this) {
                current?.close()
                current = null
            }
        }
    }
}
