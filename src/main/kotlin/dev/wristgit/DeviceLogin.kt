package dev.wristgit

import android.os.SystemClock
import org.json.JSONObject
import java.io.IOException

internal class LoginError(message: String) : IOException(message)

internal class DeviceLogin(
    private val post: (String, String) -> JSONObject = GitHub::post,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val issueWrite: Boolean = false
) {
    fun authorize(client: String, active: () -> Boolean, showCode: (String) -> Unit): String {
        val clientForm = "client_id=" + client.formEncoded()
        val data = post("device/code", clientForm + if (issueWrite) "&scope=public_repo" else "")
        if (!data.has("device_code")) throw LoginError("请检查 Client ID 和设备流设置")
        val deadline = now() + 1000L * data.getInt("expires_in")
        var interval = data.optInt("interval", 5).coerceAtLeast(1)
        showCode(data.getString("user_code"))

        val form = clientForm + "&device_code=" + data.getString("device_code").formEncoded() +
            "&grant_type=" + "urn:ietf:params:oauth:grant-type:device_code".formEncoded()
        while (active()) {
            sleep(interval * 1000L)
            if (!active() || now() >= deadline) break
            val result = post("oauth/access_token", form)
            if (result.has("access_token")) return result.getString("access_token")
            when (result.optString("error")) {
                "authorization_pending" -> continue
                "slow_down" -> interval = maxOf(interval + 5, result.optInt("interval"))
                "access_denied" -> throw LoginError("已拒绝授权")
                "expired_token" -> break
                else -> throw LoginError("请检查应用设备流配置")
            }
        }
        throw LoginError("设备码已过期")
    }
}
