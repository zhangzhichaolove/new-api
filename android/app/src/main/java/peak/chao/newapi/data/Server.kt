package peak.chao.newapi.data

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale

/** A configured deployment, including its reverse-proxy prefix, not an arbitrary request URL. */
class Server private constructor(val base: HttpUrl) {
    val address = base.toString().removeSuffix("/")
    val origin = base.newBuilder().encodedPath("/").build().toString().removeSuffix("/")
    val local: Boolean get() {
        val host = base.host
        if (':' in host) return host == "::1" || host.startsWith("fc") || host.startsWith("fd") ||
            host.substringBefore(':').toIntOrNull(16) in 0xfe80..0xfebf
        return host in loopback || host.endsWith(".local") || '.' !in host ||
            host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("169.254.") ||
            (host.startsWith("172.") && host.substringAfter('.').substringBefore('.').toIntOrNull() in 16..31)
    }

    fun url(route: String, query: Map<String, String> = emptyMap()): HttpUrl {
        require(route.startsWith("api/") || route.startsWith("pg/"))
        require(route.split('/').none { it == "." || it == ".." } && '\\' !in route)
        val builder = base.newBuilder().addPathSegments(route)
        query.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build()
    }

    companion object {
        private val loopback = setOf("localhost", "127.0.0.1", "10.0.2.2")
        fun parse(input: String, debug: Boolean): Server? {
            val raw = input.trim().trimEnd('/')
            if (raw.length !in 1..2048 || raw.any { it.isWhitespace() || it.isISOControl() || it in "\\?#" }) return null
            val authority = raw.substringAfter("://", "").substringBefore('/')
            if (authority.isBlank() || '@' in authority || authority.endsWith(':')) return null
            if (raw.contains(Regex("(?i)%2e|%2f|%5c")) || raw.split('/').any { it == "." || it == ".." }) return null
            val url = raw.toHttpUrlOrNull() ?: return null
            if (!url.isHttps && !(debug && url.host in loopback)) return null
            val path = url.encodedPath.removeSuffix("/api").trimEnd('/')
            if ("//" in url.encodedPath || path.endsWith("/api")) return null
            return Server(url.newBuilder().encodedPath("$path/").build())
        }
    }
}

class Site(val name: String, val version: String, val passwordEnabled: Boolean,
           val encrypted: Boolean, val turnstile: Boolean, private val unit: Double,
           private val currency: String, private val symbol: String, private val rate: Double,
           val navigation: Navigation, val logExport: Boolean = false, val logRangeDays: Int = 0) {
    fun amount(quota: Long): String {
        if (currency == "TOKENS") return "${number(quota)} Tokens"
        val value = quota / unit * rate
        val format = NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (kotlin.math.abs(value) < 1) 6 else 4
            minimumFractionDigits = 2
        }
        return symbol + format.format(value)
    }

    companion object {
        fun read(data: JSONObject): Site {
            if (data.opt("system_name") !is String || data.opt("version") !is String) throw ApiError(Problem.RESPONSE)
            val currency = data.optString("quota_display_type", "USD")
            val (symbol, rate) = when (currency) {
                "CNY" -> "¥" to data.optDouble("usd_exchange_rate", 1.0)
                "CUSTOM" -> data.optString("custom_currency_symbol", "") to data.optDouble("custom_currency_exchange_rate", 1.0)
                else -> "$" to 1.0
            }
            return Site(data.optString("system_name").ifBlank { "New API" }, data.optString("version"),
                data.optBoolean("password_login_enabled", true), data.optBoolean("password_login_encryption_enabled"),
                data.optBoolean("turnstile_check"), data.optDouble("quota_per_unit", 500000.0).takeIf { it.isFinite() && it > 0 } ?: 500000.0,
                currency, symbol, rate.takeIf { it.isFinite() && it > 0 } ?: 1.0, Navigation(data),
                flag(data.opt("log_export_enabled"), false), data.optInt("log_max_range_days"))
        }
    }
}

fun number(value: Long): String = NumberFormat.getIntegerInstance(Locale.getDefault()).format(value)

class Account(data: JSONObject) {
    val id = data.getLong("id")
    val username = data.getString("username")
    val name = data.optString("display_name").ifBlank { username }
    val group = data.optString("group")
    val quota = data.optLong("quota")
    val used = data.optLong("used_quota")
    val requests = data.optLong("request_count")
    val role = data.optInt("role")
    val root = role == 100
    val admin = role == 10 || root
    private val permissions = data.optJSONObject("permissions")
    private val grants = permissions?.optJSONObject("admin_permissions")
    val sidebar = if (permissions?.optBoolean("sidebar_settings", true) == false) null else data.config("sidebar_modules")
    fun can(resource: String, action: String) = root || (admin && grants?.optJSONObject(resource)?.opt(action) == true)
    init { if (id <= 0 || username.isBlank()) throw ApiError(Problem.RESPONSE) }
}

enum class Problem { CONFLICT, RESPONSE, NETWORK, TLS, LOGIN, EXPIRED, CHALLENGE, RATE, PERMISSION, REQUEST, STORAGE, REDIRECT, TOO_LARGE }
class ApiError(val problem: Problem, val detail: String = "") : Exception(problem.name)
class Challenge(val flow: String, val expiresAt: Long)
class Renewal(val sid: String, val cookie: String)
class Message(val role: String, val content: String, val model: String = "")
