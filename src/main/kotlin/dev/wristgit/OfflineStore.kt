package dev.wristgit

import android.content.SharedPreferences
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal enum class OfflineKind { REPO, README, FILE, ISSUE, COMMENT, EDIT }

internal data class OfflineKey(
    val kind: OfflineKind, val repo: String, val path: String = "", val ref: String = ""
)

internal data class OfflineItem(
    val key: OfflineKey, val text: String, val title: String = "", val time: Long = System.currentTimeMillis()
) {
    val bytes = text.toByteArray().size + title.toByteArray().size +
        key.repo.toByteArray().size + key.path.toByteArray().size + key.ref.toByteArray().size
}

/** One newest-first snapshot per account. Keys include branch and operation, never credentials. */
internal class OfflineShelf(private val drafts: Boolean) {
    private val limit = if (drafts) 12 else 40
    private val capacity = if (drafts) 512 * 1024 else 1024 * 1024
    private val ttl = (if (drafts) 30L else 7L) * 86_400_000
    private var items = emptyList<OfflineItem>()

    @Synchronized fun list(now: Long = System.currentTimeMillis()) =
        items.filter { now - it.time in 0 until ttl }

    @Synchronized fun update(key: OfflineKey, value: OfflineItem?, now: Long = System.currentTimeMillis()) {
        if (value != null && value.bytes > capacity) return
        val rest = list(now).filterNot { it.key == key }
        var remaining = capacity
        items = (listOfNotNull(value) + rest).take(limit).takeWhile {
            remaining -= it.bytes
            remaining >= 0
        }
    }

    fun encode(account: String): String {
        val array = JSONArray()
        for ((key, text, title, time) in list()) {
            array.put(JSONArray().put(key.kind.name).put(key.repo).put(key.path).put(key.ref)
                .put(text).put(title).put(time))
        }
        return JSONObject().put("account", account).put("drafts", drafts).put("items", array).toString()
    }

    fun restore(account: String, data: String) {
        val json = JSONObject(data)
        if (json.getString("account") != account || json.getBoolean("drafts") != drafts) return
        val array = json.getJSONArray("items")
        val now = System.currentTimeMillis()
        for (index in minOf(array.length(), limit) - 1 downTo 0) {
            val row = array.getJSONArray(index)
            val key = OfflineKey(OfflineKind.valueOf(row.getString(0)), row.getString(1),
                row.getString(2), row.getString(3))
            val item = OfflineItem(key, row.getString(4), row.getString(5), row.getLong(6))
            if (now - item.time in 0 until ttl) update(key, item, now)
        }
    }
}

/** Each pending request captures its own account scope. Rotation retains memory-only drafts. */
internal object Offline {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    // Retain session-only drafts while locked, but expose no account data to the UI.
    @Volatile private var retained: Scope? = null
    val current: Scope? get() = retained?.takeUnless { it.session.locked }

    @Synchronized fun bind(session: Session, prefs: SharedPreferences) {
        if (retained?.account == session.storageName && retained?.prefs === prefs) return
        retained = Scope(session, prefs)
    }

    @Synchronized fun clearSession() { retained = null }

    @Synchronized fun erase() {
        val scope = current ?: return
        scope.prefs.edit().remove("offline.files").remove("offline.drafts").apply()
        retained = Scope(scope.session, scope.prefs)
    }

    class Scope(val session: Session, val prefs: SharedPreferences) {
        val account = session.storageName
        @Volatile var memoryOnly = Build.VERSION.SDK_INT < 23 || session.compatibilityStorage || (account.isNotEmpty() && !session.persistent)
            private set

        val drafts = Book(true, "offline.drafts")
        val files = Book(false, "offline.files")

        inner class Book(draft: Boolean, private val id: String) {
            private val shelf = OfflineShelf(draft)
            private val ready = worker.submit {
                if (!memoryOnly) {
                    val box = prefs.getString(id, null) ?: return@submit
                    runCatching { session.unseal(box)?.let { shelf.restore(account, it) } }
                }
            }
            private var revision = 0L

            fun pending() = !ready.isDone

            fun list(): List<OfflineItem> {
                ready.get()
                return if (current === this@Scope) shelf.list() else emptyList()
            }

            // Called from the UI; serialize and encrypt off the main thread, coalescing keystrokes.
            fun update(key: OfflineKey, item: OfflineItem?, delay: Long = 0) {
                if (pending()) {
                    worker.execute { update(key, item, delay) }
                    return
                }
                synchronized(Offline) {
                    if (current !== this@Scope) return
                    shelf.update(key, item)
                    val expected = ++revision
                    if (memoryOnly) return
                    worker.schedule({
                        synchronized(Offline) {
                            if (retained !== this@Scope || expected != revision) return@schedule
                        }
                        val box = runCatching { session.seal(shelf.encode(account)) }.getOrNull()
                        synchronized(Offline) {
                            if (retained !== this@Scope || expected != revision) return@schedule
                            if (box == null) {
                                // A transient key failure must not delete the last encrypted snapshot.
                                memoryOnly = true
                                return@schedule
                            }
                            prefs.edit().putString(id, box).apply()
                        }
                    }, delay, TimeUnit.MILLISECONDS)
                }
            }
        }

        fun save(repo: String, file: SourceFile, ref: String? = null, readme: Boolean = false) {
            val content = file.text?.takeIf { it.isNotEmpty() } ?: return
            val key = if (readme) OfflineKey(OfflineKind.README, repo)
                else OfflineKey(OfflineKind.FILE, repo, file.entry.path, ref.orEmpty())
            files.update(key, OfflineItem(key, content))
        }
    }
}
