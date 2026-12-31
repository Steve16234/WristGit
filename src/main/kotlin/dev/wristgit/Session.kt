package dev.wristgit

import android.annotation.TargetApi
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "WristGit.session"
private const val PROVIDER = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"

internal class Session(private val prefs: SharedPreferences, private val alias: String = ALIAS) {
    var token = ""
        private set
    var login = ""
        private set
    var persistent = false
        private set

    init {
        if (Build.VERSION.SDK_INT >= 23 && prefs.contains("box")) {
            try {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, readBytes("iv")))
                val json = JSONObject(cipher.doFinal(readBytes("box")).toString(Charsets.UTF_8))
                login = json.getString("login")
                token = json.getString("token")
                persistent = true
            } catch (_: Exception) {
                clear()
            }
        }
    }

    private fun readBytes(name: String): ByteArray =
        Base64.decode(prefs.getString(name, "").orEmpty(), Base64.NO_WRAP)

    @TargetApi(23)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (store.containsAlias(alias)) return store.getKey(alias, null) as SecretKey
        val spec = KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance("AES", PROVIDER).apply { init(spec) }.generateKey()
    }

    fun save(name: String, value: String) {
        clear()
        login = name
        token = value
        if (Build.VERSION.SDK_INT < 23) return
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val json = JSONObject().put("login", name).put("token", value)
            val data = cipher.doFinal(json.toString().toByteArray())
            persistent = prefs.edit()
                .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString("box", Base64.encodeToString(data, Base64.NO_WRAP))
                .commit()
        } catch (_: Exception) {
            // Keystore unavailable: keep the session only in memory.
            prefs.edit().clear().apply()
        }
    }

    fun clear() {
        if (alias == ALIAS) CiWatch.clear()
        login = ""
        token = ""
        persistent = false
        prefs.edit().clear().apply()
    }
}
