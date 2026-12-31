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
    companion object {
        // One login per app process, including on API 19–22 across Activity recreation.
        private var primary: Session? = null
        @Synchronized fun primary(prefs: SharedPreferences): Session =
            primary ?: Session(prefs).also { primary = it }
    }

    private var owner: AccountOwner? = null
    val storageName get() = owner?.storageName.orEmpty()
    @Volatile var locked = false
        private set
    var token = ""
        private set
    var login = ""
        private set
    var persistent = false
        private set

    init {
        if (alias == ALIAS) locked = prefs.contains("locked")
        if (Build.VERSION.SDK_INT >= 23 && prefs.contains("box")) {
            runCatching { restore() }.onFailure {
                // A temporarily unavailable Keystore is not a request to erase local records.
                if (alias == ALIAS) locked = true else clear()
            }
        }
        if (alias == ALIAS && !locked) Offline.bind(this, prefs)
    }

    private fun restore() {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, readBytes("iv")))
        val json = JSONObject(cipher.doFinal(readBytes("box")).toString(Charsets.UTF_8))
        val name = json.getString("login")
        val value = json.getString("token")
        if (alias == ALIAS) {
            owner = AccountOwner(json.optString("storageName", name), json.optLong("accountId"))
            locked = locked || value.isEmpty()
        }
        if (!locked) {
            login = name
            token = value
            persistent = true
        }
    }

    private fun readBytes(name: String): ByteArray =
        Base64.decode(prefs.getString(name, "").orEmpty(), Base64.NO_WRAP)

    @TargetApi(23)
    private fun key(): SecretKey = synchronized(Session::class.java) {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (store.containsAlias(alias)) return@synchronized store.getKey(alias, null) as SecretKey
        val spec = KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        KeyGenerator.getInstance("AES", PROVIDER).apply { init(spec) }.generateKey()
    }

    // Auxiliary stores (CI names, relay configuration) do not own the app session.
    fun save(name: String, value: String) {
        check(alias != ALIAS)
        reset()
        login = name
        token = value
        persist()
    }

    /** Called only after GET /user succeeds for the supplied credential. */
    fun saveVerified(name: String, id: Long, value: String) {
        require(alias == ALIAS && name.isNotBlank() && id > 0 && value.isNotBlank())
        if (locked && owner == null && prefs.contains("box")) {
            // Retry a failed cold-start read before deciding whose data to remove.
            runCatching { restore() }
        }
        val previous = owner
        if (previous == null || !previous.matches(name, id)) {
            reset()
            owner = AccountOwner(name, id)
        } else {
            owner = previous.copy(id = id)
        }
        login = name
        token = value
        locked = false
        persist()
        Offline.bind(this, prefs)
    }

    fun expire() {
        check(alias == ALIAS)
        if (locked || owner == null) return
        locked = true
        token = ""
        login = ""
        // Replace the credential envelope with an encrypted owner-only record.
        persist()
    }

    private fun persist() {
        persistent = false
        if (Build.VERSION.SDK_INT < 23) return
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            val json = JSONObject().put("login", login).put("token", token)
            owner?.let { json.put("accountId", it.id).put("storageName", it.storageName) }
            val data = cipher.doFinal(json.toString().toByteArray())
            val saved = prefs.edit().remove("locked")
                .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                .putString("box", Base64.encodeToString(data, Base64.NO_WRAP))
                .commit()
            persistent = saved && !locked
        } catch (_: Exception) {
            // Discard obsolete credentials, not unrelated ciphertext.
            val edit = prefs.edit().remove("iv").remove("box")
            if (alias == ALIAS) edit.putString("locked", "1")
            edit.apply()
        }
    }

    // Only sealed records may leave memory. Bind records to the current account
    // and keep them distinct from the login envelope using authenticated data.
    fun seal(value: String): String? {
        if (Build.VERSION.SDK_INT < 23) return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD("offline:$storageName".toByteArray())
            val data = cipher.doFinal(value.toByteArray())
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + "." +
                Base64.encodeToString(data, Base64.NO_WRAP)
        }.getOrNull()
    }

    fun unseal(value: String): String? {
        if (Build.VERSION.SDK_INT < 23) return null
        return runCatching {
            val iv = Base64.decode(value.substringBefore('.'), Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            cipher.updateAAD("offline:$storageName".toByteArray())
            cipher.doFinal(Base64.decode(value.substringAfter('.'), Base64.NO_WRAP)).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    fun clear() {
        reset()
        if (alias == ALIAS) Offline.bind(this, prefs)
    }

    private fun reset() {
        if (alias == ALIAS) {
            Offline.clearSession()
            CiWatch.clear()
        }
        owner = null
        locked = false
        login = ""
        token = ""
        persistent = false
        prefs.edit().clear().apply()
    }
}
