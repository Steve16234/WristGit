package dev.wristgit

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SessionTest {
    // JVM Android stubs have no Keystore. Fail if sensitive values are written in plain text.
    private fun prefs(): SharedPreferences {
        val type = SharedPreferences::class.java
        val editor = Proxy.newProxyInstance(type.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "clear", "remove" -> proxy
                "apply" -> null
                "commit" -> true
                "putString" -> {
                    assertEquals("locked", args[0])
                    proxy
                }
                else -> error(method.name)
            }
        }
        return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            when (method.name) {
                "contains" -> false
                "edit" -> editor
                else -> error(method.name)
            }
        } as SharedPreferences
    }

    @After fun detach() = Offline.clearSession()

    @Test fun lockThenFailedAndSuccessfulReauthorization() {
        val session = Session(prefs())
        session.saveVerified("first", 101, "fixture")
        val scope = Offline.current!!
        val comment = OfflineKey(OfflineKind.COMMENT, "example/demo", "17")
        val issue = OfflineKey(OfflineKind.ISSUE, "example/other")
        val file = OfflineKey(OfflineKind.README, "example/demo")
        assertTrue(scope.drafts.list().isEmpty())
        assertTrue(scope.files.list().isEmpty())
        scope.drafts.update(comment, OfflineItem(comment, "comment"))
        scope.drafts.update(issue, OfflineItem(issue, "issue"))
        scope.files.update(file, OfflineItem(file, "readme"))

        session.expire()
        session.expire()
        assertTrue(session.locked && session.token.isEmpty() && session.login.isEmpty())
        assertNull(Offline.current)
        assertTrue(scope.drafts.list().isEmpty())
        assertThrows(IllegalArgumentException::class.java) { session.saveVerified("first", 0, "bad") }
        assertNull(Offline.current)

        session.saveVerified("renamed", 101, "new")
        assertSame(scope, Offline.current)
        assertEquals(2, scope.drafts.list().size)
        assertEquals("readme", scope.files.list().single().text)
        session.saveVerified("renamed", 101, "refreshed")
        assertSame(scope, Offline.current)

        session.expire()
        session.saveVerified("renamed", 202, "another")
        assertNotSame(scope, Offline.current)
        assertTrue(Offline.current!!.drafts.list().isEmpty())
        assertTrue(Offline.current!!.files.list().isEmpty())
        scope.drafts.update(issue, OfflineItem(issue, "late"))
        assertTrue(scope.drafts.list().isEmpty())
        assertTrue(Offline.current!!.drafts.list().isEmpty())
    }

    @Test fun logoutWhileLockedDiscardsRecordsEvenForSameUser() {
        val session = Session(prefs())
        session.saveVerified("a", 1, "fixture")
        val old = Offline.current!!
        session.expire()
        session.clear()
        assertFalse(session.locked)
        session.saveVerified("a", 1, "new")
        assertNotSame(old, Offline.current)
    }

    @Test fun legacyAccountsUseVerifiedLoginOnlyUntilIdIsKnown() {
        val legacy = AccountOwner("sample", 0)
        assertTrue(legacy.matches("Sample", 10))
        assertFalse(legacy.matches("other", 10))
        assertFalse(legacy.matches("sample", 0))
        assertFalse(legacy.copy(id = 10).matches("sample", 11))
    }
}
