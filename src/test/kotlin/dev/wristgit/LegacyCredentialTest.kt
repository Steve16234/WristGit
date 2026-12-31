package dev.wristgit

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import java.security.KeyPairGenerator
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class LegacyCredentialTest {
    private val pair by lazy {
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }

    @After fun detach() = Offline.clearSession()

    @Test fun legacyAuthenticatedEncryptionRoundTripAndFreshKeys() {
        val plaintext = ("fixture login / 账号 / " + "token".repeat(100)).toByteArray()
        val a = LegacyCredentialCrypto.seal(plaintext, pair)
        val b = LegacyCredentialCrypto.seal(plaintext, pair)
        assertArrayEquals(plaintext, LegacyCredentialCrypto.open(a, pair))
        assertArrayEquals(plaintext, LegacyCredentialCrypto.open(b, pair))
        assertFalse(a.wrapped.contentEquals(b.wrapped))
        assertFalse(a.iv.contentEquals(b.iv))
        assertFalse(a.ciphertext.contentEquals(b.ciphertext))
    }

    @Test fun changedEnvelopeOrWrongKeyFailsClosed() {
        val a = LegacyCredentialCrypto.seal("fixture".toByteArray(), pair)
        fun changed(bytes: ByteArray) = bytes.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        for (box in listOf(a.copy(wrapped = changed(a.wrapped)), a.copy(iv = changed(a.iv)),
            a.copy(ciphertext = changed(a.ciphertext)), a.copy(tag = changed(a.tag)))) {
            assertTrue(runCatching { LegacyCredentialCrypto.open(box, pair) }.isFailure)
        }
        val other = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        assertTrue(runCatching { LegacyCredentialCrypto.open(a, other) }.isFailure)
    }

    // A minimal in-memory preference store; no Android Keystore is available to JVM tests.
    private class MemoryPrefs {
        val values = mutableMapOf<String, Any>()
        private val type = SharedPreferences::class.java
        private fun editor(): SharedPreferences.Editor {
            val puts = mutableMapOf<String, Any>()
            val removals = mutableSetOf<String>()
            var clear = false
            fun save() {
                if (clear) values.clear()
                removals.forEach { values.remove(it) }
                values.putAll(puts)
            }
            return Proxy.newProxyInstance(type.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, m, a ->
                when (m.name) {
                    "clear" -> { clear = true; proxy }
                    "remove" -> { val key = a[0] as String; removals.add(key); puts.remove(key); proxy }
                    "putString", "putBoolean" -> {
                        val key = a[0] as String
                        puts[key] = a[1]!!
                        removals.remove(key)
                        proxy
                    }
                    "commit" -> { save(); true }
                    "apply" -> { save(); null }
                    else -> error(m.name)
                }
            } as SharedPreferences.Editor
        }
        val prefs = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, a ->
            when (m.name) {
                "contains" -> values.containsKey(a[0])
                "getString", "getBoolean" -> values[a[0]] ?: a[1]
                "edit" -> editor()
                else -> error(m.name)
            }
        } as SharedPreferences
    }

    @Test fun unencryptedStorageNeedsExplicitAccountOptInAndRestartRestoresIt() {
        val memory = MemoryPrefs()
        val first = Session(memory.prefs)
        first.saveVerified("fixture-a", 10L, "token-a")
        assertFalse(first.persistent)
        assertFalse(memory.values.containsKey("compat_box"))
        assertTrue(first.enableCompatibilityStorage())
        assertTrue(first.compatibilityStorage)
        val restarted = Session(memory.prefs)
        assertEquals("token-a", restarted.token)
        assertTrue(restarted.compatibilityStorage)
        assertTrue(restarted.persistent)
        assertTrue(restarted.disableCompatibilityStorage())
        assertFalse(memory.values.containsKey("compat_box"))
        assertFalse(memory.values.containsKey("compat_enabled"))
        assertFalse(Session(memory.prefs).persistent)
    }

    @Test fun fallbackNeverCarriesOptInAcrossAccountsAndLogoutErasesIt() {
        val memory = MemoryPrefs()
        var session = Session(memory.prefs)
        session.saveVerified("a", 10L, "token-a")
        assertTrue(session.enableCompatibilityStorage())
        session.expire()
        assertFalse(memory.values["compat_box"].toString().contains("token-a"))
        session = Session(memory.prefs)
        assertTrue(session.locked)
        assertTrue(session.token.isEmpty())
        session.saveVerified("renamed", 10L, "token-new")
        assertTrue(session.compatibilityStorage)
        session.saveVerified("other", 11L, "token-b")
        assertFalse(session.compatibilityStorage)
        assertFalse(memory.values.containsKey("compat_box"))
        assertTrue(session.enableCompatibilityStorage())
        session.clear()
        assertFalse(memory.values.containsKey("compat_box"))
        assertFalse(memory.values.containsKey("compat_enabled"))
        assertEquals("", Session(memory.prefs).token)
    }

    @Test fun encryptedEnvelopeNeverFallsBackToStalePlaintextOnReadFailure() {
        val memory = MemoryPrefs()
        memory.values["box"] = "bad"
        memory.values["compat_enabled"] = true
        memory.values["compat_box"] = "{\"login\":\"a\",\"token\":\"stale\",\"accountId\":1}"
        val session = Session(memory.prefs)
        assertTrue(session.locked)
        assertTrue(session.token.isEmpty())
        assertFalse(session.compatibilityStorage)
        assertEquals("bad", memory.values["box"])
    }
}
