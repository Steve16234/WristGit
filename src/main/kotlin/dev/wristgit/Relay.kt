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

    override fun toString() = "RelayConfig($address, pin=$fingerprint, token=redacted)"

    companion object {
        fun parse(address: String, pin: String, token: String): RelayConfig {
            val raw = address.trim()
            val uri = try { URI(if (raw.contains("://")) raw else "https://$raw") }
                catch (_: Exception) { throw IllegalArgumentException("线路地址无效") }
            val host = uri.host?.removePrefix("[")?.removeSuffix("]")?.lowercase(Locale.ROOT)
            require(uri.scheme.equals("https", ignoreCase = true) && host != null &&
                uri.port in 1..65535 && uri.rawUserInfo == null &&
                uri.rawPath.orEmpty() in setOf("", "/") && uri.rawQuery == null && uri.rawFragment == null) {
                "请输入主机:端口，或 https://主机:端口"
            }
            val fingerprint = pin.trim().replace(":", "").lowercase(Locale.ROOT)
            require(fingerprint.matches(Regex("[0-9a-f]{64}"))) { "请输入证书 SHA-256 指纹" }
            val value = token.trim().lowercase(Locale.ROOT)
            require(value.matches(Regex("[0-9a-fA-F]{64}"))) { "请输入服务端生成的 64 位十六进制访问令牌" }
            return RelayConfig(host, uri.port, fingerprint, value)
        }
    }
}

internal enum class RelaySource(val key: String, val label: String) {
    BUILT_IN("builtin", "内置线路"),
    CUSTOM("custom", "自定义线路");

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

/** GitHub content hosts used for avatars, release assets, source archives and raw files. */
private val contentHosts = setOf(
    "avatars.githubusercontent.com", "release-assets.githubusercontent.com",
    "raw.githubusercontent.com", "codeload.github.com"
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
    fun open(url: URL): RoutedConnection {
        require(url.protocol == "https" && relayHostAllowed(url.host) && url.port in setOf(-1, 443))
        if (!enabled) return RoutedConnection(url.openConnection() as HttpURLConnection)
        val selected = config ?: throw IOException("加速线路配置不完整，请检查设置")
        val bridge = RelayBridge(selected, url.host)
        return try {
            RoutedConnection(url.openConnection(bridge.proxy) as HttpURLConnection, bridge)
        } catch (e: Exception) {
            bridge.close()
            throw e
        }
    }
}

internal class RoutedConnection(
    val connection: HttpURLConnection,
    private val bridge: RelayBridge? = null
) : Closeable {
    val relayFailure get() = bridge?.failure
    override fun close() {
        try { connection.disconnect() } finally { bridge?.close() }
    }
}

/** Read one HTTP header block, without consuming any following TLS handshake bytes. */
internal fun readTunnelHeader(input: InputStream, max: Int = 8192): String {
    val buffer = java.io.ByteArrayOutputStream()
    var matched = 0
    val end = byteArrayOf(13, 10, 13, 10)
    while (buffer.size() < max) {
        val value = input.read()
        if (value < 0) throw IOException("线路连接提前关闭")
        buffer.write(value)
        matched = if (value.toByte() == end[matched]) matched + 1 else if (value == 13) 1 else 0
        if (matched == end.size) return buffer.toString("US-ASCII")
    }
    throw IOException("线路响应头超出限制")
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
        throw CertificateException("客户端证书不受信任")
    }
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val cert = chain.firstOrNull() ?: throw CertificateException("线路未提供证书")
        cert.checkValidity()
        val actual = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
        val expected = config.fingerprint.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        if (!MessageDigest.isEqual(actual, expected)) throw CertificateException("线路证书指纹不匹配")
    }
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
            if (!validConnect(header, host)) throw IOException("线路仅允许 GitHub HTTPS 请求")

            val raw = Socket()
            remote = raw
            if (closed.get()) { raw.close(); return }
            raw.connect(InetSocketAddress(config.host, config.port), 9000)
            raw.soTimeout = 12000
            val ssl = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf(pinnedTrust(config)), SecureRandom())
            }.socketFactory.createSocket(raw, config.host, config.port, true) as SSLSocket
            remote = ssl
            if (closed.get()) { ssl.close(); return }
            ssl.enabledProtocols = ssl.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
            ssl.startHandshake()
            val proxyRequest = "CONNECT $host:443 HTTP/1.1\r\nHost: $host:443\r\n" +
                "Proxy-Authorization: Bearer ${config.token}\r\n\r\n"
            ssl.getOutputStream().apply { write(proxyRequest.toByteArray(Charsets.US_ASCII)); flush() }
            when (relayResponseCode(readTunnelHeader(ssl.getInputStream()))) {
                200 -> Unit
                407 -> throw IOException("加速线路访问令牌无效")
                403 -> throw IOException(if (isLogHost(host) || isContentHost(host)) "线路不支持该地址，请更新加速服务端"
                    else "加速线路拒绝该 GitHub 请求")
                else -> throw IOException("加速线路未建立 GitHub 连接")
            }
            local.getOutputStream().apply {
                write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
            established = true
            local.soTimeout = 0
            ssl.soTimeout = 30000
            Thread({
                try { pipe(local.getInputStream(), ssl.getOutputStream()) } catch (_: IOException) { }
                finally { close() }
            }, "wristgit-relay-upload").apply { isDaemon = true }.start()
            pipe(ssl.getInputStream(), local.getOutputStream())
        } catch (e: Exception) {
            if (!established && !closed.get()) {
                failure = when (e) {
                    is javax.net.ssl.SSLException -> "加速线路 TLS 校验失败，请检查证书指纹"
                    is java.net.SocketTimeoutException -> "加速线路连接超时"
                    else -> if (e.message?.startsWith("加速线路") == true) e.message
                        else "无法连接加速线路，请检查地址、端口和服务状态"
                }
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
