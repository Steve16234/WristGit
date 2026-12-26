package dev.wristgit

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceLoginTest {
    private var time = 0L
    private val waits = mutableListOf<Long>()
    private val requests = mutableListOf<Pair<String, String>>()
    private val challenge = JSONObject()
        .put("device_code", "a+b")
        .put("user_code", "ABCD")
        .put("expires_in", 60)

    private fun login(vararg responses: JSONObject): DeviceLogin {
        val replies = (listOf(challenge) + responses).iterator()
        return DeviceLogin(
            post = { path, form ->
                requests.add(path to form)
                replies.next()
            },
            now = { time },
            sleep = { delay ->
                waits.add(delay)
                time += delay
            }
        )
    }

    @Test fun pollsUntilApprovedAndHonorsSlowDown() {
        val flow = login(
            JSONObject().put("error", "authorization_pending"),
            JSONObject().put("error", "slow_down").put("interval", 12),
            JSONObject().put("access_token", "approved")
        )
        val codes = mutableListOf<String>()
        val result = flow.authorize("client", { true }) { codes.add(it) }
        assertEquals("approved", result)
        assertEquals(listOf("ABCD"), codes)
        assertEquals(listOf(5000L, 5000L, 12000L), waits)
        assertEquals("device/code" to "client_id=client", requests.first())
        assertTrue(requests.drop(1).all { (path, form) ->
            path == "oauth/access_token" && form.contains("&device_code=a%2Bb&")
        })
    }

    @Test fun writePermissionRequiresExplicitOptIn() {
        val flow = DeviceLogin(
            post = { path, form ->
                requests.add(path to form)
                if (path == "device/code") challenge else JSONObject().put("access_token", "approved")
            }, now = { time }, sleep = { time += it }, issueWrite = true
        )
        assertEquals("approved", flow.authorize("client", { true }) {})
        assertEquals("device/code" to "client_id=client&scope=public_repo", requests.first())
        assertTrue(!requests.last().second.contains("scope="))
    }

    @Test fun rejectsDeniedAuthorization() {
        val flow = login(JSONObject().put("error", "access_denied"))
        val error = assertThrows(LoginError::class.java) {
            flow.authorize("client", { true }) {}
        }
        assertEquals("已拒绝授权", error.message)
    }

    @Test fun doesNotPollAfterExpiry() {
        challenge.put("expires_in", 5)
        val error = assertThrows(LoginError::class.java) {
            login().authorize("client", { true }) {}
        }
        assertEquals("设备码已过期", error.message)
        assertEquals(1, requests.size)
    }

    @Test fun cancellationDuringWaitStopsPolling() {
        assertThrows(LoginError::class.java) {
            login().authorize("client", { time == 0L }) {}
        }
        assertEquals(listOf(5000L), waits)
        assertEquals(1, requests.size)
    }
}
