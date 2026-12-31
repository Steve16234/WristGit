package dev.wristgit

import java.security.KeyPair
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.GeneralSecurityException
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Versioned encrypt-then-MAC envelope for devices without Keystore AES (API 19–22).
 * Only the RSA private key needs the Android Keystore. Both data keys are random
 * for every record, wrapped by RSA, and never persisted unencrypted.
 */
internal data class LegacyCredentialBox(
    val wrapped: ByteArray, val iv: ByteArray, val ciphertext: ByteArray, val tag: ByteArray
)

internal object LegacyCredentialCrypto {
    private const val WRAP = "RSA/ECB/PKCS1Padding"
    private const val ENCRYPT = "AES/CBC/PKCS5Padding"
    private const val MAC = "HmacSHA256"
    private val domain = "WristGit.session.legacy.v1".toByteArray(Charsets.UTF_8)
    private const val KEY_BYTES = 48
    private const val MAX_BYTES = 64 * 1024

    fun seal(plaintext: ByteArray, pair: KeyPair): LegacyCredentialBox {
        require(plaintext.size <= MAX_BYTES)
        val publicKey = pair.public as? RSAPublicKey ?: throw GeneralSecurityException("Invalid legacy key")
        require(publicKey.modulus.bitLength() >= 2048)
        val random = SecureRandom()
        val keys = ByteArray(KEY_BYTES).apply { random.nextBytes(this) }
        val iv = ByteArray(16).apply { random.nextBytes(this) }
        try {
            val wrap = Cipher.getInstance(WRAP).apply { init(Cipher.ENCRYPT_MODE, publicKey, random) }
            val wrapped = wrap.doFinal(keys)
            val ciphertext = Cipher.getInstance(ENCRYPT).apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys, 0, 16, "AES"), IvParameterSpec(iv))
            }.doFinal(plaintext)
            return LegacyCredentialBox(wrapped, iv, ciphertext, tag(keys, wrapped, iv, ciphertext))
        } finally {
            keys.fill(0)
        }
    }

    fun open(box: LegacyCredentialBox, pair: KeyPair): ByteArray {
        val publicKey = pair.public as? RSAPublicKey ?: throw GeneralSecurityException("Invalid legacy key")
        require(publicKey.modulus.bitLength() >= 2048)
        require(box.wrapped.size == (publicKey.modulus.bitLength() + 7) / 8)
        require(box.iv.size == 16 && box.tag.size == 32)
        require(box.ciphertext.isNotEmpty() && box.ciphertext.size % 16 == 0 && box.ciphertext.size <= MAX_BYTES + 16)
        val keys = Cipher.getInstance(WRAP).apply { init(Cipher.DECRYPT_MODE, pair.private) }.doFinal(box.wrapped)
        try {
            require(keys.size == KEY_BYTES)
            if (!MessageDigest.isEqual(box.tag, tag(keys, box.wrapped, box.iv, box.ciphertext))) {
                throw GeneralSecurityException("Invalid legacy credential authentication")
            }
            // Authenticate the IV and ciphertext before any CBC decryption.
            return Cipher.getInstance(ENCRYPT).apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(keys, 0, 16, "AES"), IvParameterSpec(box.iv))
            }.doFinal(box.ciphertext)
        } finally {
            keys.fill(0)
        }
    }

    private fun tag(keys: ByteArray, wrapped: ByteArray, iv: ByteArray, ciphertext: ByteArray): ByteArray =
        Mac.getInstance(MAC).run {
            init(SecretKeySpec(keys, 16, 32, MAC))
            update(domain)
            update(wrapped)
            update(iv)
            doFinal(ciphertext)
        }
}
