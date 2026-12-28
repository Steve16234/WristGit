package dev.wristgit

import android.os.SystemClock
import org.json.JSONObject
import java.io.IOException

internal class LoginError(message: String) : IOException(message)

internal fun appClientIdValid(value: String) = value.matches(Regex("Iv[A-Za-z0-9]{13,28}"))

internal class DeviceLogin(
    private val post: (String, String) -> JSONObject = GitHub::post,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val githubApp: Boolean = false
) {
    fun authorize(client: String, active: () -> Boolean, showCode: (String) -> Unit): String {
        if (githubApp && !appClientIdValid(client)) throw LoginError(str(R.string.s_0237))
        val clientForm = "client_id=" + client.formEncoded()
        // Workflow dispatch requires repo even on public repositories. GitHub Apps use installation permissions.
        val scope = if (githubApp) "" else "&scope=" + "repo user notifications gist workflow read:org project".formEncoded()
        val data = post("device/code", clientForm + scope)
        if (data.optString("error") == "device_flow_disabled") throw LoginError(str(R.string.s_0238))
        if (!data.has("device_code")) throw LoginError(str(R.string.s_0239))
        val deadline = now() + 1000L * data.getInt("expires_in")
        var interval = data.optInt("interval", 5).coerceAtLeast(1)
        showCode(data.getString("user_code"))

        val form = clientForm + "&device_code=" + data.getString("device_code").formEncoded() +
            "&grant_type=" + "urn:ietf:params:oauth:grant-type:device_code".formEncoded()
        while (active()) {
            sleep(interval * 1000L)
            if (!active() || now() >= deadline) break
            val result = post("oauth/access_token", form)
            if (result.has("access_token")) {
                val token = result.getString("access_token")
                if (token.isBlank() || (githubApp && !token.startsWith("ghu_"))) {
                    throw LoginError(str(R.string.s_0240))
                }
                return token
            }
            when (result.optString("error")) {
                "authorization_pending" -> continue
                "slow_down" -> interval = maxOf(interval + 5, result.optInt("interval"))
                "access_denied" -> throw LoginError(str(R.string.s_0241))
                "expired_token" -> break
                else -> throw LoginError(str(R.string.s_0242))
            }
        }
        throw LoginError(str(R.string.s_0243))
    }
}
