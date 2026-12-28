package dev.wristgit

import android.content.Context
import android.os.Build
import android.util.Log
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * TLS compatibility for Android 4.4 through 7.0 (API 19-24).
 *
 * Those releases keep TLS 1.2 disabled by default, and their system CA store predates
 * ISRG Root X1, which GitHub's certificates chain to. Without these adjustments every
 * HTTPS request fails there. Only platform APIs are used because Play Services is not
 * available on every ROM. Android 7.1.1+ already has both and keeps its defaults.
 *
 * Delete once minSdk >= 25.
 */
internal object LegacyTls {
    private const val TAG = "WristGit"
    private const val MESSAGE = "Legacy TLS setup failed; using platform defaults"

    fun install(context: Context) {
        if (Build.VERSION.SDK_INT >= 25) return
        try {
            val contextSsl = SSLContext.getInstance("TLS")
            contextSsl.init(
                null,
                arrayOf(CombinedTrustManager(systemTrust(), bundledTrust(context))),
                null
            )
            HttpsURLConnection.setDefaultSSLSocketFactory(ProtocolSocketFactory(contextSsl.socketFactory))
        } catch (e: Exception) {
            Log.w(TAG, MESSAGE, e)
        }
    }

    /** Enables TLS 1.2/1.3 on a socket factory used by connections this app creates itself. */
    fun modernProtocols(delegate: SSLSocketFactory): SSLSocketFactory = ProtocolSocketFactory(delegate)

    private fun systemTrust(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw IllegalStateException("No system X509TrustManager")
    }

    private fun bundledTrust(context: Context): X509TrustManager {
        val certificate = context.resources.openRawResource(R.raw.isrg_root_x1).use { input ->
            CertificateFactory.getInstance("X.509").generateCertificate(input) as X509Certificate
        }
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null, null)
        store.setCertificateEntry("isrg-root-x1", certificate)
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(store)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /** Trusts the system roots first, then the bundled ISRG Root X1 as a fallback. */
    private class CombinedTrustManager(
        private val system: X509TrustManager,
        private val bundled: X509TrustManager
    ) : X509TrustManager {
        override fun getAcceptedIssuers(): Array<X509Certificate> =
            system.acceptedIssuers + bundled.acceptedIssuers

        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            throw CertificateException("Client certificates are not accepted")
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            try {
                system.checkServerTrusted(chain, authType)
            } catch (e: CertificateException) {
                try {
                    bundled.checkServerTrusted(chain, authType)
                } catch (_: CertificateException) {
                    throw e
                }
            }
        }
    }

    private class ProtocolSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun createSocket(): Socket = enable(delegate.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            enable(delegate.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = enable(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            enable(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = enable(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            enable(delegate.createSocket(address, port, localAddress, localPort))

        private fun enable(socket: Socket): Socket {
            if (socket is SSLSocket) {
                val wanted = socket.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }
                if (wanted.isNotEmpty()) socket.enabledProtocols = wanted.toTypedArray()
            }
            return socket
        }
    }
}
