package dev.wristgit

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal fun String.formEncoded(): String = URLEncoder.encode(this, "UTF-8")

internal object GitHub {
    class Unauthorized : IOException("凭据无效或已过期")

    fun get(path: String, token: String) =
        request("https://api.github.com$path", token = token)

    fun post(endpoint: String, form: String) =
        request("https://github.com/login/$endpoint", form = form)

    private fun request(url: String, token: String = "", form: String? = null): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            with(connection) {
                connectTimeout = 9000
                readTimeout = 12000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("User-Agent", "WristGit/0.2.1")
                setRequestProperty("Accept", "application/json")
                if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
                if (form != null) {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    outputStream.use { it.write(form.toByteArray()) }
                }
                return when (val code = responseCode) {
                    200 -> inputStream.bufferedReader().use { JSONObject(it.readText()) }
                    401 -> throw Unauthorized()
                    403, 429 -> throw IOException("访问受限，请稍后再试")
                    else -> throw IOException("GitHub HTTP $code")
                }
            }
        } finally {
            connection.disconnect()
        }
    }
}
