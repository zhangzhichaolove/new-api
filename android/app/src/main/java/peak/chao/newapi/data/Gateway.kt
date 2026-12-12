package peak.chao.newapi.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resumeWithException

private const val REFRESH = "api/user/auth/refresh"
private const val LOGOUT = "api/user/auth/logout"
private const val MAX_BODY = 8L * 1024 * 1024
private class Reply(val json: JSONObject, val cookie: String?)
private class Access(val token: String, val expires: Long, val user: Account, val renewal: Renewal?)
private fun now() = System.currentTimeMillis() / 1000

/** Prevent follow-ups (including HTTP 503 Retry-After: 0) from replaying a write. */
private class JsonWrite(body: JSONObject) : RequestBody() {
    private val bytes = body.toString().toByteArray()
    override fun contentType() = "application/json; charset=utf-8".toMediaType()
    override fun contentLength() = bytes.size.toLong()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
}

/** One immutable server per client. No global cookie jar or redirects. */
class Gateway(
    val server: Server,
    private val persist: (Renewal?) -> Unit = {},
    private val expired: () -> Unit = {},
) : AutoCloseable {
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS).writeTimeout(20, TimeUnit.SECONDS).build()
    private val reads = http.newBuilder().retryOnConnectionFailure(true).build()
    private val rotation = Mutex()
    @Volatile private var access: Access? = null
    @Volatile private var closed = false
    private var challenge: Challenge? = null
    val personal get() = access?.renewal == null

    override fun close() {
        if (closed) return
        closed = true
        access = null
        challenge = null
        http.dispatcher.cancelAll()
        // Closing a pooled TLS socket can write close_notify, even after the response was read.
        http.dispatcher.executorService.execute { http.connectionPool.evictAll() }
    }

    private suspend fun request(
        route: String, method: String = "GET", query: Map<String, String> = emptyMap(),
        body: JSONObject? = null, token: String? = null, renewal: Renewal? = null,
    ): Reply {
        if (closed) throw CancellationException()
        val url = server.url(route, query)
        val builder = Request.Builder().url(url).header("Accept", "application/json")
            .header("Cache-Control", "no-store").header("User-Agent", "NewApi/Android")
        if (token != null) builder.header("Authorization", "Bearer $token")
        if (renewal != null) {
            require(route == REFRESH || route == LOGOUT)
            builder.header("Origin", server.origin).header("X-Auth-Session", renewal.sid)
                .header("Cookie", "new_api_refresh=${renewal.cookie}")
        }
        val payload = if (method == "GET") null else JsonWrite(body ?: JSONObject())
        val client = if (method == "GET") reads else http
        val call = client.newCall(builder.method(method, payload).build())
        call.timeout().timeout(if (route.startsWith("pg/")) 100 else 20, TimeUnit.SECONDS)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    cont.resumeWithException(ApiError(if (e is SSLException) Problem.TLS else Problem.NETWORK))
                }
                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            when (it.code) {
                                in 300..399 -> throw ApiError(Problem.REDIRECT)
                                401 -> if (!route.startsWith("pg/")) throw ApiError(Problem.EXPIRED)
                                403 -> throw ApiError(Problem.PERMISSION)
                                429 -> throw ApiError(Problem.RATE)
                            }
                            val content = it.body ?: throw ApiError(Problem.RESPONSE)
                            if (content.contentLength() > MAX_BODY || content.source().request(MAX_BODY + 1)) throw ApiError(Problem.TOO_LARGE)
                            val json = JSONObject(content.string())
                            // The playground can also return a provider 401, independent of our login.
                            if (it.code == 401 && json.optString("code").startsWith("AUTH_")) throw ApiError(Problem.EXPIRED)
                            if (!it.isSuccessful || json.optBoolean("success", true).not() || json.has("error")) {
                                if (route.startsWith("api/user/login")) throw ApiError(Problem.LOGIN)
                                val detail = json.optJSONObject("error")?.optString("message") ?: json.optString("message")
                                throw ApiError(Problem.REQUEST, detail.take(240))
                            }
                            if (route.startsWith("api/") && !json.optBoolean("success")) throw ApiError(Problem.RESPONSE)
                            val cookie = Cookie.parseAll(url, it.headers).firstOrNull { c ->
                                c.name == "new_api_refresh" && c.httpOnly && c.expiresAt > System.currentTimeMillis() &&
                                    c.domain == url.host && (!c.secure || url.isHttps)
                            }
                            Reply(json, cookie?.value)
                        }
                    }
                    cont.resumeWith(result)
                }
            })
        }
    }

    suspend fun status() = Site.read(request("api/status").json.getJSONObject("data"))

    suspend fun login(site: Site, username: String, password: String): Account? {
        challenge = null
        if (!site.passwordEnabled || site.turnstile) throw ApiError(Problem.PERMISSION)
        val payload = JSONObject().put("username", username.trim())
        if (site.encrypted) {
            val key = request("api/user/login/encryption-key").json.getJSONObject("data")
            val kid = key.getString("kid")
            val encoded = withContext(Dispatchers.Default) { encryptedPassword(password, key.getString("public_key"), kid) }
            payload.put("password_encrypted", encoded).put("encryption_key_id", kid)
        } else payload.put("password", password)
        val reply = request("api/user/login", "POST", body = payload)
        val data = reply.json.getJSONObject("data")
        if (!data.optBoolean("require_verification")) return accept(reply)
        val supported = data.getJSONArray("methods").objects().any { it.optString("method") == "2fa" && it.optBoolean("available") }
        if (!supported || data.optString("flow_token").isBlank()) throw ApiError(Problem.CHALLENGE)
        challenge = Challenge(data.getString("flow_token"), data.getLong("expires_at"))
        return null
    }

    fun cancelChallenge() { challenge = null }
    suspend fun verify(code: String): Account {
        val current = challenge ?: throw ApiError(Problem.LOGIN)
        if (current.expiresAt <= now()) {
            challenge = null
            throw ApiError(Problem.EXPIRED)
        }
        val payload = JSONObject().put("flow_token", current.flow).put("method", "2fa").put("code", code.trim())
        val reply = request("api/user/login/verify", "POST", body = payload)
        if (challenge !== current) throw ApiError(Problem.LOGIN)
        challenge = null
        return accept(reply)
    }

    suspend fun personalLogin(token: String): Account {
        if (token.isBlank() || token.any { it.code !in 33..126 } || token.startsWith("sk-")) throw ApiError(Problem.LOGIN)
        val user = Account(request("api/user/self", token = token).json.getJSONObject("data"))
        access = Access(token, Long.MAX_VALUE, user, null)
        return user
    }

    private suspend fun accept(reply: Reply, expected: Renewal? = null): Account {
        val data = reply.json.getJSONObject("data")
        val sid = data.getJSONObject("session").opt("sid") as? String ?: throw ApiError(Problem.RESPONSE)
        val token = data.opt("access_token") as? String ?: throw ApiError(Problem.RESPONSE)
        val expires = data.getLong("access_expires_at")
        val user = Account(data.getJSONObject("user"))
        if (data.optString("token_type") != "Bearer" || sid.isBlank() || token.isBlank() || expires <= now() ||
            (expected != null && (sid != expected.sid || access?.user?.id?.let { it != user.id } == true))) throw ApiError(Problem.EXPIRED)
        val cookie = reply.cookie?.takeIf { it.isNotBlank() } ?: throw ApiError(Problem.RESPONSE)
        val renewal = Renewal(sid, cookie)
        withContext(Dispatchers.IO) { if (!closed) persist(renewal) }
        if (closed) throw CancellationException()
        access = Access(token, expires, user, renewal)
        return user
    }

    suspend fun restore(renewal: Renewal): Account = rotation.withLock {
        accept(request(REFRESH, "POST", renewal = renewal), renewal)
    }

    private suspend fun validAccess(stale: Access? = null): Access = rotation.withLock {
        val current = access ?: throw ApiError(Problem.EXPIRED)
        if (current !== stale && current.expires > now() + 30) return@withLock current
        try {
            val renewal = current.renewal ?: throw ApiError(Problem.EXPIRED)
            accept(request(REFRESH, "POST", renewal = renewal), renewal)
            access ?: throw ApiError(Problem.EXPIRED)
        } catch (e: ApiError) {
            if (e.problem == Problem.EXPIRED || e.problem == Problem.PERMISSION) invalidate()
            throw e
        }
    }

    private suspend fun invalidate() {
        access = null
        withContext(Dispatchers.IO) { if (!closed) persist(null) }
        if (!closed) expired()
    }

    suspend fun logout(saved: Renewal? = null) = rotation.withLock {
        val current = access
        access = null
        val renewal = current?.renewal ?: saved ?: return@withLock
        request(LOGOUT, "POST", token = current?.token, renewal = renewal)
        Unit
    }

    private suspend fun authorized(route: String, method: String = "GET", query: Map<String, String> = emptyMap(), body: JSONObject? = null): JSONObject {
        val auth = validAccess()
        try {
            return request(route, method, query, body, auth.token).json
        } catch (e: ApiError) {
            if (e.problem != Problem.EXPIRED) throw e
            // Never replay chat, key creation, or another write on a failed response.
            if (method != "GET") {
                if (access === auth) invalidate()
                throw e
            }
            val fresh = validAccess(auth)
            try {
                return request(route, query = query, token = fresh.token).json
            } catch (retry: ApiError) {
                if (retry.problem == Problem.EXPIRED && access === fresh) invalidate()
                throw retry
            }
        }
    }

    suspend fun account() = Account(authorized("api/user/self").getJSONObject("data"))
    suspend fun usage(start: Long, end: Long): List<JSONObject> = authorized("api/data/self", query = mapOf(
        "start_timestamp" to start.toString(), "end_timestamp" to end.toString()
    )).optJSONArray("data").objects()

    suspend fun models(): List<String> {
        val list = authorized("api/user/models").optJSONArray("data") ?: return emptyList()
        return List(list.length()) { list.getString(it) }.filter(String::isNotBlank).distinct().sorted()
    }

    suspend fun chat(model: String, messages: List<Message>): String {
        val turns = JSONArray()
        messages.forEach { turns.put(JSONObject().put("role", it.role).put("content", it.content)) }
        val payload = JSONObject().put("model", model).put("messages", turns).put("stream", false)
        val reply = authorized("pg/chat/completions", "POST", body = payload)
        return reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            .takeIf { it.isNotBlank() && it != "null" } ?: throw ApiError(Problem.RESPONSE)
    }

    suspend fun page(kind: CollectionKind, page: Int, params: Map<String, String> = emptyMap(), size: Int = 20): Page {
        val route = if (kind == CollectionKind.KEYS && params.containsKey("keyword")) "api/token/search" else kind.route
        val data = authorized(route, query = params + mapOf("p" to page.toString(), "size" to size.toString())).getJSONObject("data")
        val items = data.optJSONArray("items").objects()
        return Page(items, data.optInt("total", items.size))
    }

    suspend fun createKey(name: String, quota: Long?, expires: Long) {
        val payload = JSONObject().put("name", name).put("unlimited_quota", quota == null)
            .put("remain_quota", quota ?: 0).put("expired_time", expires)
        authorized("api/token/", "POST", body = payload)
    }
    suspend fun setKeyStatus(id: Long, enabled: Boolean) {
        authorized("api/token/", "PUT", mapOf("status_only" to "true"),
            JSONObject().put("id", id).put("status", if (enabled) 1 else 2))
    }
    suspend fun deleteKey(id: Long) { authorized("api/token/$id", "DELETE") }
    suspend fun fullKey(id: Long): String {
        val key = authorized("api/token/$id/key", "POST").getJSONObject("data").getString("key")
        if (key.isBlank() || '*' in key) throw ApiError(Problem.RESPONSE)
        return if (key.startsWith("sk-")) key else "sk-$key"
    }
    suspend fun subscriptions() = authorized("api/subscription/self").getJSONObject("data").optJSONArray("all_subscriptions").objects()
    suspend fun sessions() = authorized("api/user/sessions").optJSONArray("data").objects()
    suspend fun notice() = request("api/notice").json.optString("data")
}

enum class CollectionKind(val route: String) {
    KEYS("api/token/"), LOGS("api/log/self"), TASKS("api/task/self"), AUDIT("api/audit/self"),
    TOPUPS("api/user/topup/self"), CHANNELS("api/channel/"), USERS("api/user/")
}
class Page(val items: List<JSONObject>, val total: Int)
fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length()) { getJSONObject(it) }
