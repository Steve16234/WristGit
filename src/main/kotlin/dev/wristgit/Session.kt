package dev.wristgit

import android.annotation.TargetApi
import android.content.SharedPreferences
import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import java.security.KeyPair
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val ALIAS = "WristGit.session"
private const val PROVIDER = "AndroidKeyStore"
private const val TRANSFORMATION = "AES/GCM/NoPadding"

internal class Session(private val prefs: SharedPreferences, private val alias: String = ALIAS,
                       private val legacyKeys: ((Boolean) -> KeyPair)? = null) {
    companion object {
        // One login per app process, including on API 19–22 across Activity recreation.
        private var primary: Session? = null
        @Synchronized fun primary(context: Context, prefs: SharedPreferences): Session =
            primary ?: Session(prefs, legacyKeys = LegacySessionKeyStore(context.applicationContext)::pair)
                .also { primary = it }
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
    var compatibilityStorage = false
        private set

    init {
        if (alias == ALIAS) locked = prefs.contains("locked")
        if ((Build.VERSION.SDK_INT >= 23 || alias == ALIAS) && hasEnvelope()) {
            runCatching { restore() }.onFailure {
                // A temporarily unavailable Keystore is not a request to erase local records.
                if (alias == ALIAS) locked = true else clear()
            }
        }
        if (alias == ALIAS && !locked) Offline.bind(this, prefs)
    }

    private fun hasEnvelope() = prefs.contains("box") ||
        (alias == ALIAS && prefs.contains("compat_enabled") && prefs.contains("compat_box"))

    private fun restore() {
        // Never downgrade an unreadable encrypted record to a plaintext one.
        val json = if (prefs.contains("box")) {
            val data = if (prefs.contains("legacy_wrapped")) {
                val pair = checkNotNull(legacyKeys).invoke(false)
                LegacyCredentialCrypto.open(LegacyCredentialBox(
                    readBytes("legacy_wrapped"), readBytes("iv"), readBytes("box"), readBytes("legacy_tag")
                ), pair)
            } else {
                check(Build.VERSION.SDK_INT >= 23)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, readBytes("iv")))
                cipher.doFinal(readBytes("box"))
            }
            JSONObject(data.toString(Charsets.UTF_8))
        } else {
            check(alias == ALIAS && prefs.getBoolean("compat_enabled", false))
            JSONObject(checkNotNull(prefs.getString("compat_box", null))).also {
                compatibilityStorage = true
            }
        }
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
    private fun key(create: Boolean = true): SecretKey = synchronized(Session::class.java) {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        if (store.containsAlias(alias)) return@synchronized store.getKey(alias, null) as SecretKey
        check(create) { "Session encryption key unavailable" }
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
        if (locked && owner == null && hasEnvelope()) {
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
        // Replace the credential envelope with an owner-only record, never the expired token.
        persist()
    }

    private fun identityJson(): String = JSONObject().put("login", login).put("token", token)
        .also { json -> owner?.let { json.put("accountId", it.id).put("storageName", it.storageName) } }
        .toString()

    private fun clearEnvelope(edit: SharedPreferences.Editor): SharedPreferences.Editor =
        edit.remove("iv").remove("box").remove("legacy_wrapped").remove("legacy_tag")
            .remove("compat_enabled").remove("compat_box").remove("locked")

    private fun persistCompatibility(): Boolean {
        check(alias == ALIAS && compatibilityStorage)
        return clearEnvelope(prefs.edit())
            .putBoolean("compat_enabled", true)
            .putString("compat_box", identityJson())
            .commit()
    }

    /** Offered only with an explicit confirmation for the current signed-in account. */
    fun enableCompatibilityStorage(): Boolean {
        if (alias != ALIAS || locked || token.isBlank() || persistent) return false
        compatibilityStorage = true
        persist()
        return persistent
    }

    /** Remove the plaintext record first; try Keystore again, otherwise memory-only. */
    fun disableCompatibilityStorage(): Boolean {
        if (alias != ALIAS || !compatibilityStorage) return false
        if (!prefs.edit().remove("compat_enabled").remove("compat_box").commit()) return false
        compatibilityStorage = false
        persist()
        return true
    }

    private fun persist() {
        persistent = false
        if (Build.VERSION.SDK_INT < 23 && legacyKeys == null && !compatibilityStorage) return
        try {
            val json = identityJson().toByteArray(Charsets.UTF_8)
            val edit = clearEnvelope(prefs.edit())
            if (Build.VERSION.SDK_INT >= 23) {
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.ENCRYPT_MODE, key())
                val data = cipher.doFinal(json)
                edit.putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                    .putString("box", Base64.encodeToString(data, Base64.NO_WRAP))
            } else {
                val pair = checkNotNull(legacyKeys).invoke(true)
                val box = LegacyCredentialCrypto.seal(json, pair)
                edit.putString("legacy_wrapped", Base64.encodeToString(box.wrapped, Base64.NO_WRAP))
                    .putString("legacy_tag", Base64.encodeToString(box.tag, Base64.NO_WRAP))
                    .putString("iv", Base64.encodeToString(box.iv, Base64.NO_WRAP))
                    .putString("box", Base64.encodeToString(box.ciphertext, Base64.NO_WRAP))
            }
            check(edit.commit()) { "Session storage failed" }
            compatibilityStorage = false
            persistent = !locked
        } catch (_: Exception) {
            // Only a previous explicit opt-in for THIS account permits unencrypted storage.
            if (alias == ALIAS && compatibilityStorage && runCatching { persistCompatibility() }.getOrDefault(false)) {
                persistent = !locked
                return
            }
            // Discard obsolete credentials, not unrelated ciphertext.
            compatibilityStorage = false
            val edit = clearEnvelope(prefs.edit())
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
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, iv))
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
        compatibilityStorage = false
        prefs.edit().clear().commit()
    }
}
