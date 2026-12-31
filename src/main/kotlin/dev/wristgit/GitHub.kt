package dev.wristgit

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder

internal fun String.formEncoded(): String = URLEncoder.encode(this, "UTF-8")

internal object GitHub {
    @Volatile private var relay = RelayState()
    private val routeHealth = RouteHealth()
    val accelerationEnabled get() = relay.enabled

    fun configureRelay(enabled: Boolean, config: RelayConfig?) {
        val current = relay
        val unchanged = current.enabled == enabled && when {
            current.config == null -> config == null
            config == null -> false
            else -> current.config.matches(config)
        }
        // Opening settings or returning from a login page re-applies preferences; keep the
        // remembered direct failure so the route plan is not reset on every UI action.
        if (unchanged) return
        relay = RelayState(enabled, config)
        routeHealth.reset()
        if (!enabled || config == null) RelayProxy.shutdown()
    }

    fun testRelay(config: RelayConfig): Long {
        val start = System.nanoTime()
        request("https://api.github.com/rate_limit", route = RelayState(true, config), forceRelay = true)
        return (System.nanoTime() - start) / 1_000_000
    }

    class Unauthorized : IOException(str(R.string.s_0280))

    class NotFound : IOException(str(R.string.s_0265))

    fun get(path: String, token: String) =
        JSONObject(request("https://api.github.com$path", token = token))

    fun list(path: String, token: String) =
        JSONArray(request("https://api.github.com$path", token = token))

    fun post(endpoint: String, form: String) =
        // Device Flow requests only exchange a short-lived code; retrying on the other route
        // after a transport failure cannot duplicate a repository write.
        JSONObject(request("https://github.com/login/$endpoint", form = form, idempotent = true))

    fun createIssue(repo: String, token: String, draft: IssueDraft): Int =
        publishIssue(repo, token, draft, ::get) { path, auth, payload ->
            JSONObject(request("https://api.github.com$path", token = auth, json = payload.toString()))
        }

    fun jobLog(repo: String, job: Long, step: Int?, token: String) =
        fetchJobLog(relay, logPath(repo, job, step), token)

    /** Open a public GitHub URL through the configured route (relay when enabled). */
    fun open(url: URL): RoutedConnection = relay.open(url)

    /** Route candidates for [host]: direct only when acceleration is off, otherwise direct-first. */
    fun routePlan(host: String, retryable: Boolean): List<Route> =
        if (!relay.enabled) listOf(Route.DIRECT) else routeHealth.plan(host, retryable)

    fun open(url: URL, route: Route): RoutedConnection = relay.open(url, route)

    fun recordRoute(host: String, route: Route, success: Boolean) =
        routeHealth.record(host, route, success)

    fun dispatch(path: String, token: String, payload: JSONObject) {
        request("https://api.github.com$path", token = token, json = payload.toString(), dispatch = true)
    }

    fun change(path: String, token: String, method: String, data: JSONObject? = null): String {
        require(token.isNotBlank() && method in setOf("POST", "PUT", "PATCH", "DELETE"))
        return request("https://api.github.com$path", token = token, json = data?.toString(), method = method)
    }

    fun exists(path: String, token: String): Boolean = try {
        request("https://api.github.com$path", token = token, probe = true)
        true
    } catch (_: NotFound) {
        false
    }

    /** A request GitHub answered with an error status; transport fallback must not retry it. */
    private class Answered(val error: IOException) : IOException()

    private fun request(url: String, token: String = "", form: String? = null,
                        json: String? = null, route: RelayState = relay, dispatch: Boolean = false,
                        method: String? = null, probe: Boolean = false, forceRelay: Boolean = false,
                        idempotent: Boolean = false): String {
        val target = URL(url)
        val host = target.host
        val retryable = idempotent || (method == null && form == null && json == null)
        val plan = when {
            forceRelay -> listOf(Route.RELAY)
            !route.enabled -> listOf(Route.DIRECT)
            else -> routeHealth.plan(host, retryable)
        }
        var failure: IOException? = null
        for (candidate in plan) {
            val handle = try {
                route.open(target, candidate)
            } catch (e: IOException) {
                routeHealth.record(host, candidate, false)
                failure = e
                continue
            }
            var released = false
            try {
                val result = exchange(handle, token, form, json, dispatch, method, probe,
                    directProbe = candidate == Route.DIRECT && route.enabled)
                handle.release()
                released = true
                routeHealth.record(host, candidate, true)
                return result
            } catch (e: Answered) {
                routeHealth.record(host, candidate, true)
                throw e.error
            } catch (e: IOException) {
                val reason = handle.relayFailure
                failure = if (reason != null) IOException(reason, e) else e
                routeHealth.record(host, candidate, false)
                if (!retryable) break
            } finally {
                if (!released) runCatching { handle.close() }
            }
        }
        throw failure ?: IOException(str(R.string.s_0271))
    }

    private fun exchange(handle: RoutedConnection, token: String, form: String?, json: String?,
                         dispatch: Boolean, method: String?, probe: Boolean, directProbe: Boolean): String {
        val connection = handle.connection
        with(connection) {
            connectTimeout = if (directProbe) 4000 else 9000
            readTimeout = 12000
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("User-Agent", "WristGit/0.6.4")
            setRequestProperty("Accept", "application/json")
            if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
            if (method != null) {
                requestMethod = method
                setRequestProperty("Accept", "application/vnd.github+json")
                if (json == null && method != "DELETE") {
                    doOutput = true
                    setFixedLengthStreamingMode(0)
                    outputStream.close()
                }
            }
            if (json != null) {
                if (method == null) requestMethod = "POST"
                doOutput = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val bytes = json.toByteArray(Charsets.UTF_8)
                if (dispatch || method != null) setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            } else if (form != null) {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                outputStream.use { it.write(form.toByteArray()) }
            }
            val code = responseCode
            if (probe && code == 204) return ""
            if (method != null) {
                if (code in 200..202) return inputStream.bufferedReader().use { it.readText() }
                if (code == 204 || code == 205) return ""
                throw Answered(changeFailure(code))
            }
            if (json != null) {
                if (dispatch) {
                    if (code == 204 || code == 200) return ""
                    throw Answered(dispatchFailure(code, getHeaderField("X-RateLimit-Remaining")))
                }
                if (code == 201) return inputStream.bufferedReader().use { it.readText() }
                throw Answered(issueFailure(code, getHeaderField("X-RateLimit-Remaining")))
            }
            return when (code) {
                200 -> inputStream.bufferedReader().use { it.readText() }
                401 -> throw Answered(Unauthorized())
                404 -> throw Answered(NotFound())
                403 -> throw Answered(IOException(if (getHeaderField("X-RateLimit-Remaining") == "0")
                    str(R.string.s_0273) else str(R.string.s_0229)))
                429 -> throw Answered(IOException(str(R.string.s_0273)))
                else -> throw Answered(IOException("GitHub HTTP $code"))
            }
        }
    }
}
