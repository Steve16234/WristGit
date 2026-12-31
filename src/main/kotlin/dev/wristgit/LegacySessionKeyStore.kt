package dev.wristgit

import android.annotation.TargetApi
import android.content.Context
import android.security.KeyPairGeneratorSpec
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.X509EncodedKeySpec
import java.util.Calendar
import javax.security.auth.x500.X500Principal

/** Only used by the primary login session; other stores retain their existing policy.
 * Never regenerate a missing key while restoring an existing record.
 */
@TargetApi(19)
@Suppress("DEPRECATION")
internal class LegacySessionKeyStore(private val context: Context) {
    companion object {
        private const val ALIAS = "WristGit.session.legacy-rsa.v1"
        private const val PROVIDER = "AndroidKeyStore"
    }

    fun pair(create: Boolean): KeyPair = synchronized(LegacySessionKeyStore::class.java) {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            check(create) { "Legacy session key unavailable" }
            val start = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }.time
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 30) }.time
            val spec = KeyPairGeneratorSpec.Builder(context)
                .setAlias(ALIAS)
                .setSubject(X500Principal("CN=WristGit legacy session"))
                .setSerialNumber(BigInteger.ONE)
                .setStartDate(start)
                .setEndDate(end)
                .setKeySize(2048)
                .build()
            KeyPairGenerator.getInstance("RSA", PROVIDER).apply { initialize(spec) }.generateKeyPair()
            store.load(null)
        }
        val privateKey = store.getKey(ALIAS, null) as? PrivateKey
            ?: error("Legacy session key unavailable")
        val certificate = store.getCertificate(ALIAS) ?: error("Legacy session certificate unavailable")
        // Public encryption can use a normal provider, while private decryption stays in Keystore.
        val publicKey = KeyFactory.getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(certificate.publicKey.encoded))
        KeyPair(publicKey, privateKey)
    }
}
