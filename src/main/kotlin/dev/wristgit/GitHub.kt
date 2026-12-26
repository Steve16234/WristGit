package dev.wristgit

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder

internal fun String.formEncoded(): String = URLEncoder.encode(this, "UTF-8")

internal object GitHub {
    @Volatile private var relay = RelayState()
    val accelerationEnabled get() = relay.enabled

    fun configureRelay(enabled: Boolean, config: RelayConfig?) {
        relay = RelayState(enabled, config)
    }

    fun testRelay(config: RelayConfig): Long {
        val start = System.nanoTime()
        request("https://api.github.com/rate_limit", route = RelayState(true, config))
        return (System.nanoTime() - start) / 1_000_000
    }

    class Unauthorized : IOException("凭据无效或已过期")

    class NotFound : IOException("内容不存在或无权访问")

    fun get(path: String, token: String) =
        JSONObject(request("https://api.github.com$path", token = token))

    fun list(path: String, token: String) =
        JSONArray(request("https://api.github.com$path", token = token))

    fun post(endpoint: String, form: String) =
        JSONObject(request("https://github.com/login/$endpoint", form = form))

    fun createIssue(repo: String, token: String, draft: IssueDraft): Int =
        publishIssue(repo, token, draft, ::get) { path, auth, payload ->
            JSONObject(request("https://api.github.com$path", token = auth, json = payload.toString()))
        }

    private fun request(url: String, token: String = "", form: String? = null,
                        json: String? = null, route: RelayState = relay): String {
        val handle = route.open(URL(url))
        val connection = handle.connection
        try {
            with(connection) {
                connectTimeout = 9000
                readTimeout = 12000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", "WristGit/0.4.0")
                setRequestProperty("Accept", "application/json")
                if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
                if (json != null) {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                } else if (form != null) {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    outputStream.use { it.write(form.toByteArray()) }
                }
                val code = responseCode
                if (json != null) {
                    if (code == 201) return inputStream.bufferedReader().use { it.readText() }
                    throw issueFailure(code, getHeaderField("X-RateLimit-Remaining"))
                }
                return when (code) {
                    200 -> inputStream.bufferedReader().use { it.readText() }
                    401 -> throw Unauthorized()
                    404 -> throw NotFound()
                    403, 429 -> throw IOException("访问受限，请稍后再试")
                    else -> throw IOException("GitHub HTTP $code")
                }
            }
        } catch (e: IOException) {
            val reason = handle.relayFailure
            if (reason != null) throw IOException(reason, e)
            throw e
        } finally {
            handle.close()
        }
    }
}
