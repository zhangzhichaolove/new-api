package peak.chao.newapi.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class Area(val route: String, val web: String, val module: String, val rootOnly: Boolean = false) {
    STATS("api/data/", "dashboard/overview", "detail"),
    CHANNELS("api/channel/", "channels", "channel"),
    MODELS("api/models/", "models/metadata", "models"),
    PREFILLS("api/prefill_group/", "models/metadata", "models"),
    VENDORS("api/vendors/", "models/vendors", "models"),
    MONITORS("api/monitor/models", "model-monitor", "models"),
    DEPLOYMENTS("api/deployments/", "models/deployments", "models"),
    USERS("api/user/", "users", "user"),
    PLANS("api/subscription/admin/plans", "subscriptions", "subscription"),
    CODES("api/redemption/", "redemption-codes", "redemption"),
    ORDERS("api/user/topup", "users", "user"),
    LOGS("api/log/", "usage-logs/common", "log"),
    AUDIT("api/audit", "usage-logs/audit", "audit"),
    TASKS("api/task", "usage-logs/task", "task"),
    DRAWINGS("api/mj/", "usage-logs/drawing", "midjourney"),
    PRICES("api/option/model_pricing", "system-settings/billing/model-pricing", "setting", true),
    OPTIONS("api/option/", "system-settings", "setting", true),
    OAUTH("api/custom-oauth-provider/", "system-settings/auth", "setting", true),
    PLUGINS("api/plugin/task", "task-plugins", "setting", true),
    PROCESSING("api/request_plugin/instances", "request-processing", "setting", true),
    NODES("api/system-info/instances", "system-info", "setting", true),
    JOBS("api/system-task/list", "system-info", "setting", true);

    fun allowed(site: Site, user: Account): Boolean {
        if (!user.admin || (rootOnly && !user.root)) return false
        val section = if (this in listOf(STATS, LOGS, AUDIT, TASKS, DRAWINGS)) "console" else "admin"
        if (!site.navigation.menu(user, section, module)) return false
        return when (this) {
            CHANNELS -> user.can("channel", "read")
            AUDIT -> user.can("audit", "read")
            MONITORS -> site.navigation.visible("modelMonitor", user)
            else -> true
        }
    }

    fun webAddress(server: Server) = server.base.newBuilder().addPathSegments(web).build().toString()
}

internal fun JSONObject.recordId(): Long = optLong("id").takeIf { it > 0 } ?: throw ApiError(Problem.RESPONSE)

internal fun JSONObject.enabled(area: Area) = when (area) {
    Area.MONITORS -> optInt("enabled") == 1
    Area.PLANS, Area.PLUGINS, Area.PROCESSING, Area.OAUTH -> optBoolean("enabled")
    else -> optInt("status") == 1
}

internal fun JSONObject.title(area: Area): String = when (area) {
    Area.MODELS, Area.MONITORS, Area.PRICES, Area.LOGS -> text("model_name")
    Area.USERS -> text("username")
    Area.OPTIONS -> text("key")
    Area.PLANS -> text("title")
    Area.ORDERS -> text("trade_no")
    Area.DEPLOYMENTS -> text("deployment_name")
    Area.AUDIT, Area.TASKS, Area.DRAWINGS -> text("action")
    Area.NODES -> text("node_name")
    Area.JOBS -> text("type")
    Area.PLUGINS -> optJSONObject("meta")?.text("name").orEmpty()
    else -> text("name")
}.ifBlank { "#${text("id")}" }

internal fun safeSegment(value: String): String {
    if (value.isBlank() || value == "." || value == ".." || value.any { it in "/\\?#" || it.isISOControl() }) throw ApiError(Problem.REQUEST)
    return value
}

internal const val PAGE_SIZE = 20

/** All management traffic shares the selected server and its existing authentication/refresh rules. */
internal class Management(private val api: Gateway, private val site: Site, val area: Area) {
    internal suspend fun call(route: String = area.route, method: String = "GET", params: Map<String, String> = emptyMap(),
                             body: JSONObject? = null, channelAction: String = "read", alsoAllowed: (Account) -> Boolean = { true }) =
        api.authorized(route, method, params, body) { user ->
            area.allowed(site, user) && alsoAllowed(user) && (area != Area.CHANNELS || user.can("channel", channelAction))
        }

    suspend fun page(page: Int, query: String, category: String = "", filters: Map<String, String> = emptyMap()): Page = withContext(Dispatchers.Default) {
        require(page in 1..100000000 && area.filterKeys().containsAll(filters.keys))
        val start = (page - 1) * PAGE_SIZE
        val local = area in listOf(Area.OAUTH, Area.PREFILLS, Area.PLANS, Area.MONITORS, Area.PRICES, Area.OPTIONS, Area.NODES, Area.PLUGINS, Area.PROCESSING)
        if (local) {
            val reply = call()
            val rows = when (area) {
                Area.PLANS -> reply.getJSONArray("data").objects().map { it.getJSONObject("plan") }
                Area.MONITORS -> reply.getJSONObject("data").optJSONArray("items").objects()
                Area.PRICES -> reply.getJSONObject("data").getJSONArray("entries").objects()
                Area.OPTIONS -> if (category == "credentials") writeOnlyOptions.sorted().map { JSONObject().put("key", it) }
                else optionRows(reply).filter {
                    val key = it.text("key")
                    editableOption(key) && (category.isEmpty() || optionGroup(key) == category)
                }.sortedWith(compareBy({ it.text("key") !in featuredOptions }, { it.text("key") }))
                Area.OAUTH -> reply.optJSONArray("data").objects().onEach { it.remove("client_secret") }
                Area.PROCESSING -> reply.getJSONObject("data").optJSONArray("instances").objects().onEach { it.remove("config") }
                else -> reply.getJSONArray("data").objects()
            }.filter { it.title(area).contains(query, ignoreCase = true) }
            return@withContext Page(rows.drop(start).take(PAGE_SIZE), rows.size)
        }
        if (area == Area.JOBS) {
            val result = call(params = mapOf("offset" to start.toString(), "limit" to PAGE_SIZE.toString()))
            return@withContext Page(result.optJSONArray("data").objects(), result.getInt("total"))
        }
        val params = mutableMapOf("p" to page.toString(), "page_size" to PAGE_SIZE.toString())
        params.putAll(filters.filterValues { it.isNotBlank() })
        var path = area.route
        val searchFilters = when (area) {
            Area.MODELS -> "vendor" in params
            Area.USERS -> listOf("group", "role", "status").any(params::containsKey)
            Area.CHANNELS -> "model" in params
            else -> false
        }
        if (query.isNotBlank() || searchFilters) {
            val key = when (area) {
                Area.ORDERS -> "keyword"
                Area.LOGS -> "model_name"
                Area.AUDIT -> "username"
                Area.TASKS -> "task_id"
                Area.DRAWINGS -> "mj_id"
                else -> { path += "search"; "keyword" }
            }
            params[key] = query
        }
        val data = call(path, params = params).getJSONObject("data")
        val items = data.optJSONArray("items").objects()
        if (area == Area.CHANNELS) items.forEach { it.remove("key") }
        Page(items, data.optInt("total", items.size))
    }

    suspend fun detail(row: JSONObject): JSONObject = when (area) {
        Area.CHANNELS, Area.USERS, Area.VENDORS, Area.MODELS, Area.CODES, Area.OAUTH -> {
            val data = call(area.route + row.recordId()).getJSONObject("data")
            if (data.recordId() != row.recordId()) throw ApiError(Problem.RESPONSE)
            if (area == Area.CHANNELS) data.remove("key")
            if (area == Area.OAUTH) data.remove("client_secret")
            data
        }
        else -> row
    }

    suspend fun save(original: JSONObject?, fields: JSONObject, channelMode: String = "single"): List<String> {
        val id = original?.recordId()
        val method = if (id == null) "POST" else "PUT"
        val body = JSONObject(fields.toString())
        if (id != null) body.put("id", id)
        val response = when (area) {
            Area.CHANNELS -> {
                body.remove("status")
                if (body.text("key").isBlank()) body.remove("key")
                val bindingChanged = body.changesBindings(original)
                if (original == null) {
                    require(channelMode in listOf("single", "batch", "random", "polling"))
                    val envelope = JSONObject().put("channel", body)
                    if (channelMode == "random" || channelMode == "polling") {
                        envelope.put("mode", "multi_to_single").put("multi_key_mode", channelMode)
                    } else envelope.put("mode", channelMode)
                    call(method = method, body = envelope, channelAction = "sensitive_write",
                        alsoAllowed = { !bindingChanged || it.can("task_plugin", "bind") })
                } else {
                    if (body.text("base_url") == original.text("base_url")) body.remove("base_url")
                    val sensitive = body.optInt("type", original.optInt("type")) != original.optInt("type") ||
                        listOf("key", "base_url", "openai_organization", "header_override", "param_override", "setting", "other", "settings", "key_mode", "multi_key_mode").any(body::has)
                    api.authorized(area.route, method, body = body) {
                        area.allowed(site, it) && it.can("channel", "write") && (!sensitive || it.can("channel", "sensitive_write")) &&
                            (!bindingChanged || it.can("task_plugin", "bind"))
                    }
                }
            }
            Area.USERS -> {
                val keys = if (id == null) listOf("username", "display_name", "password") else listOf("username", "display_name", "group", "remark")
                val user = JSONObject()
                keys.forEach { user.put(it, body.getString(it)) }
                if (id == null) user.put("role", 1) else user.put("id", id)
                call(method = method, body = user)
            }
            Area.MODELS, Area.VENDORS -> {
                body.put("status", original?.optInt("status", 1) ?: 1)
                if (area == Area.VENDORS && original != null) body.put("version", original.text("version"))
                call(method = method, body = body)
            }
            Area.PLANS -> {
                // PUT replaces the entire plan, including provider IDs and reset schedules.
                val plan = original?.let { JSONObject(it.toString()) } ?: JSONObject().put("enabled", true).put("currency", "USD")
                body.keys().forEach { plan.put(it, body.get(it)) }
                call(area.route + (id?.let { "/$it" } ?: ""), method, body = JSONObject().put("plan", plan))
            }
            Area.OAUTH -> {
                body.remove("id")
                if (body.text("client_secret").isBlank()) body.remove("client_secret")
                require(id != null || body.has("client_secret"))
                require(body.text("slug").matches(Regex("[a-z0-9-]+")))
                require(oauthEndpoints.all { validHttpsEndpoint(body.text(it)) })
                call(area.route + (id?.toString() ?: ""), method, body = body)
            }
            Area.PREFILLS -> {
                require(body.text("name").isNotBlank())
                when (body.text("type")) {
                    "model", "tag" -> {
                        val items = body.getString("items").lines().map(String::trim).filter(String::isNotBlank).distinct()
                        require(items.isNotEmpty())
                        body.put("items", JSONArray(items))
                    }
                    "endpoint" -> require(body.text("items").isNotBlank())
                    else -> throw ApiError(Problem.REQUEST)
                }
                call(method = method, body = body)
            }
            Area.CODES -> call(method = method, body = body)
            Area.MONITORS -> call(method = "POST", body = JSONObject().put("model_name", body.getString("model_name")))
            else -> throw ApiError(Problem.PERMISSION)
        }
        return if (area == Area.CODES && id == null) response.getJSONArray("data").strings() else emptyList()
    }

    suspend fun toggle(row: JSONObject) {
        val enable = !row.enabled(area)
        val status = if (enable) 1 else 2
        when (area) {
            Area.CHANNELS -> call("api/channel/${row.recordId()}/status", "POST", body = JSONObject().put("status", status), channelAction = "operate")
            Area.MODELS, Area.CODES -> {
                if (area == Area.CODES && row.optInt("status") == 3) throw ApiError(Problem.REQUEST)
                val body = JSONObject().put("id", row.recordId()).put("status", if (area == Area.MODELS && !enable) 0 else status)
                call(method = "PUT", params = mapOf("status_only" to "true"), body = body)
            }
            Area.PLANS -> call("${area.route}/${row.recordId()}", "PATCH", body = JSONObject().put("enabled", enable))
            Area.MONITORS -> call("${area.route}/${safeSegment(row.getString("model_name"))}/toggle", "PUT", mapOf("enabled" to if (enable) "1" else "0"))
            Area.PLUGINS -> call("${area.route}/${safeSegment(row.getJSONObject("meta").getString("key"))}/status", "POST", body = JSONObject().put("enabled", enable))
            else -> throw ApiError(Problem.PERMISSION)
        }
    }

    suspend fun delete(row: JSONObject) {
        val route = when (area) {
            Area.CHANNELS, Area.MODELS, Area.VENDORS, Area.CODES, Area.PREFILLS, Area.OAUTH -> area.route + row.recordId()
            Area.MONITORS -> area.route + "/" + safeSegment(row.getString("model_name"))
            Area.DEPLOYMENTS -> area.route + safeSegment(row.getString("id"))
            Area.NODES -> { require(row.text("status") == "stale"); area.route + "/" + safeSegment(row.getString("node_name")) }
            else -> throw ApiError(Problem.PERMISSION)
        }
        call(route, "DELETE", channelAction = "sensitive_write")
    }

    suspend fun renameDeployment(row: JSONObject, name: String) {
        require(area == Area.DEPLOYMENTS && name.isNotBlank())
        call("${area.route}${safeSegment(row.getString("id"))}/name", "PUT", body = JSONObject().put("name", name.trim()))
    }

    suspend fun missingModels(): List<String> {
        require(area == Area.MODELS)
        val response = call("api/models/missing")
        // A nil Go slice means that every active channel model has metadata.
        if (response.has("data") && response.isNull("data")) return emptyList()
        return response.getJSONArray("data").strings()
    }

    suspend fun prefills(): List<JSONObject> {
        require(area == Area.MODELS || area == Area.CHANNELS)
        return call(Area.PREFILLS.route, alsoAllowed = { Area.PREFILLS.allowed(site, it) })
            .optJSONArray("data").objects().filter { if (area == Area.CHANNELS) it.text("type") == "model" else it.text("type") in listOf("tag", "endpoint") }
    }

    suspend fun availableModels(): List<String> {
        require(area == Area.MONITORS)
        return call("api/monitor/available-models").optJSONArray("data").objects()
            .filterNot { it.optBoolean("is_monitored") }.map { it.getString("model_name") }
    }

    suspend fun verification(operation: VerifiedOperation): VerificationMethods {
        if (area != operation.area) throw ApiError(Problem.PERMISSION)
        val data = call("api/verify/methods", params = mapOf("scope" to operation.scope), alsoAllowed = operation::allowed).getJSONObject("data")
        if (data.text("scope") != operation.scope) throw ApiError(Problem.RESPONSE)
        val methods = data.getJSONArray("methods").objects().filter { it.opt("available") == true }
            .map { it.text("method") }.filter { if (operation is ChannelKeyRead) it == "2fa" else it in listOf("session", "password", "2fa") }
        return VerificationMethods(methods, site.encrypted || data.optBoolean("password_encryption_enabled"))
    }

    suspend fun verifyAndExecute(operation: VerifiedOperation, requirements: VerificationMethods, method: String, input: String): JSONObject {
        if (area != operation.area || method !in requirements.methods || (operation is ChannelKeyRead && method != "2fa")) {
            throw ApiError(Problem.PERMISSION)
        }
        val context = operation.context()
        val payload = JSONObject().put("method", method).put("scope", operation.scope).put("context", context)
        when (method) {
            "2fa" -> payload.put("code", input.trim())
            "password" -> if (requirements.encrypted) {
                val key = call("api/user/login/encryption-key").getJSONObject("data")
                val kid = key.getString("kid")
                val cipher = withContext(Dispatchers.Default) { encryptedPassword(input, key.getString("public_key"), kid) }
                payload.put("password_encrypted", cipher).put("encryption_key_id", kid)
            } else payload.put("password", input)
            "session" -> Unit
            else -> throw ApiError(Problem.PERMISSION)
        }
        val proof = call("api/verify", "POST", body = payload, alsoAllowed = operation::allowed).getJSONObject("data")
        val token = proof.opt("proof_token") as? String ?: throw ApiError(Problem.RESPONSE)
        if (proof.text("scope") != operation.scope || proof.text("method") != method || token.isBlank() ||
            proof.optLong("expires_at") <= System.currentTimeMillis() / 1000) throw ApiError(Problem.PERMISSION)
        // Consume the operation-bound proof immediately. A retry must verify again.
        return api.authorized(operation.route, operation.method, body = operation.body(), proof = token) {
            area.allowed(site, it) && operation.allowed(it)
        }
    }

    suspend fun adjustQuota(user: JSONObject, mode: String, value: Long) {
        require(area == Area.USERS && mode in listOf("add", "subtract", "override"))
        require(value in 0..9007199254740991L && (mode == "override" || value > 0))
        call("api/user/manage", "POST", body = JSONObject().put("id", user.recordId()).put("action", "add_quota").put("mode", mode).put("value", value))
    }

    suspend fun bind(plan: JSONObject, userId: Long) {
        require(area == Area.PLANS && userId > 0)
        call("api/subscription/admin/bind", "POST", body = JSONObject().put("user_id", userId).put("plan_id", plan.recordId()))
    }

    suspend fun complete(order: JSONObject) {
        require(area == Area.ORDERS && order.text("status") == "pending" && order.text("trade_no").isNotBlank())
        call("api/user/topup/complete", "POST", body = JSONObject().put("trade_no", order.getString("trade_no")))
    }

    // Fresh installations do not persist these keys until the first edit. The status
    // endpoint and the Web console treat an absent navigation value as the default.
    private fun optionRows(reply: JSONObject): List<JSONObject> {
        val rows = reply.getJSONArray("data").objects().toMutableList()
        for (name in listOf("HeaderNavModules", "SidebarModulesAdmin")) {
            if (rows.none { it.text("key") == name }) rows.add(JSONObject().put("key", name).put("value", ""))
        }
        if (rows.none { it.text("key") == "model_deployment.ionet.enabled" }) {
            rows.add(JSONObject().put("key", "model_deployment.ionet.enabled").put("value", "false"))
        }
        return rows
    }

    suspend fun updateOption(key: String, value: String, previous: String? = null) {
        require(area == Area.OPTIONS && editableOption(key))
        if (previous != null) {
            val current = optionRows(call()).singleOrNull { it.text("key") == key }
            if (current == null || current.text("value") != previous) throw ApiError(Problem.CONFLICT)
        }
        if (optionGroup(key) == "policy") {
            call("api/option/request_policy", "PATCH", body = JSONObject().put("options", JSONObject().put(key, value)))
        } else call(method = "PUT", body = JSONObject().put("key", key).put("value", value))
    }

    suspend fun preview(name: String, pricing: JSONObject): JSONObject {
        require(area == Area.PRICES && name.isNotBlank())
        return call("${area.route}/preview", "POST", body = JSONObject().put("model_name", name).put("pricing", pricing))
            .getJSONObject("data").getJSONObject("effective")
    }

    suspend fun priceEntry(name: String): JSONObject {
        require(area == Area.PRICES && name.isNotBlank())
        val snapshot = call(params = mapOf("model" to name)).getJSONObject("data")
        return snapshot.getJSONArray("entries").objects().firstOrNull { it.text("model_name") == name }
            ?: JSONObject().put("model_name", name).put("version", snapshot.getString("empty_version"))
    }

    suspend fun changePrice(entry: JSONObject, prices: JSONObject, reset: Boolean) {
        require(area == Area.PRICES && entry.text("model_name").isNotBlank() && entry.text("version").isNotBlank())
        val change = JSONObject().put("model_name", entry.getString("model_name")).put("expected_version", entry.getString("version"))
            .put("pricing", prices).put("reset", reset)
        call(method = "PATCH", body = JSONObject().put("changes", JSONArray().put(change)))
    }
}

// Credentials, security policy and computed metadata require the server's dedicated workflows.
private val protectedSetting = Regex("(?i)(password|secret|private.?key|access.?key|api.?key|token$|signing|credential|passkey|oauth|^smtp|^auth|^webauthn|payment_compliance|compliance_|configured$|^access_token|^github|^linuxdo|^discord|^wechat|^weixin|^sso|auth_enabled|^two_factor|^passkey|^ssrf|^password|^captcha|^auth_setting|^session_setting|^model_deployment|^waffo|^stripe|^creem|^epay|^payment_setting|^billing_setting\\.|^request_plugin|^resend|^turnstile|^telegram|^oidc|^login|^twofa|^session|^security|^custom_oauth)")
private val featuredOptions = setOf("HeaderNavModules", "SidebarModulesAdmin", "SystemName", "Logo", "Notice", "ServerAddress", "RetryTimes", "GroupRatio")
private val requests = setOf("RetryTimes", "AutomaticRetryStatusCodes", "AutomaticDisableStatusCodes", "AutomaticDisableKeywords",
    "AutomaticDisableChannelEnabled", "AutomaticEnableChannelEnabled", "ChannelDisableThreshold", "monitor_setting.auto_test_channel_enabled",
    "monitor_setting.auto_test_channel_minutes", "monitor_setting.channel_test_concurrency", "monitor_setting.channel_test_mode")
internal fun optionGroup(key: String): String = when {
    key in requests || key.startsWith("channel_affinity_setting.") -> "policy"
    key.startsWith("SMTP") || key in setOf("EmailProvider", "ResendFrom") -> "mail"
    key in authOptions || key.startsWith("Email") || key == "RegisterEnabled" -> "auth"
    key in paymentOptions || key in setOf("Price", "CustomCallbackAddress") -> "wallet"
    key in featuredOptions && key != "GroupRatio" || key.startsWith("console_setting.") || key in listOf("HomePageContent", "Footer", "About") -> "site"
    key.contains("RateLimit", true) || key.contains("rate_limit", true) -> "limit"
    listOf("wallet", "quota", "currency", "exchange", "topup", "group", "checkin", "ratio", "pay").any { key.contains(it, true) } -> "wallet"
    listOf("model", "channel", "gemini", "claude", "grok").any { key.contains(it, true) } -> "model"
    else -> "other"
}
internal fun editableOption(key: String) = key.isNotBlank() && key !in writeOnlyOptions &&
    (!protectedSetting.containsMatchIn(key) || key in authOptions || key in paymentOptions || key in mailOptions || key == "model_deployment.ionet.enabled") && key !in setOf(
    "TaskPluginMarketplaceSources", "TaskPluginDisabledFactoryKeys", "metadata_sync_lock",
    "ModelPrice", "ModelRatio", "CompletionRatio", "CacheRatio", "CreateCacheRatio", "ImageRatio", "AudioRatio", "AudioCompletionRatio", "CompletionRatioMeta"
)

internal class VerificationMethods(val methods: List<String>, val encrypted: Boolean)
