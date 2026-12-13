package peak.chao.newapi.data

import org.json.JSONArray
import org.json.JSONObject
import peak.chao.newapi.data.Area.*

/** Keep the verification context, target and write together. No caller supplies a proof destination. */
internal sealed interface VerifiedOperation {
    val area: Area
    val route: String
    val scope: String
    val method: String
    fun context(): JSONObject
    fun allowed(user: Account): Boolean
    fun body(): JSONObject?
}

internal class ChannelKeyRead(private val channel: Long) : VerifiedOperation {
    init { require(channel > 0) }
    override val area = CHANNELS
    override val route = "api/channel/$channel/key"
    override val scope = "channel.key.read"
    override val method = "POST"
    override fun context() = JSONObject().put("channel_id", channel)
    override fun allowed(user: Account) = user.root
    override fun body() = JSONObject()
}

internal class UserOperation(val id: Long, val action: String, private val fields: JSONObject = JSONObject(),
                            private val binding: String = "", private val provider: Long = 0) : VerifiedOperation {
    override val area = USERS
    init {
        require(if (action == "create") id == 0L else id > 0)
        when (action) {
            "create" -> require(fields.text("username").isNotBlank() && fields.text("password").isNotBlank())
            "update" -> require(fields.text("username").isNotBlank() && (fields.text("password").isNotBlank() || fields.optJSONObject("admin_permissions") != null))
            "unbind" -> require(binding in listOf("email", "github", "discord", "oidc", "wechat", "telegram", "linuxdo"))
            "oauth" -> require(provider > 0)
            else -> require(action in listOf("enable", "disable", "promote", "demote", "delete", "reset_passkey", "2fa"))
        }
    }
    override val scope = when (action) {
        "delete", "create", "update" -> "admin.user.$action"
        "reset_passkey" -> "admin.user.passkey.reset"
        "2fa" -> "admin.user.2fa.disable"
        "unbind", "oauth" -> "admin.user.binding.clear"
        else -> "admin.user.manage"
    }
    override val route = when (action) {
        "create", "update" -> "api/user/"
        "reset_passkey", "2fa" -> "api/user/$id/$action"
        "unbind" -> "api/user/$id/bindings/$binding"
        "oauth" -> "api/user/$id/oauth/bindings/$provider"
        else -> "api/user/manage"
    }
    override val method = when (action) {
        "update" -> "PUT"
        "reset_passkey", "2fa", "unbind", "oauth" -> "DELETE"
        else -> "POST"
    }
    override fun allowed(user: Account) = user.admin && user.id != id &&
        (user.root || (action !in listOf("promote", "demote", "create") && !fields.has("admin_permissions")))

    override fun context(): JSONObject {
        if (action == "create") return JSONObject().put("role", 10)
        val ctx = JSONObject().put("user_id", id)
        when {
            action == "unbind" -> ctx.put("binding_type", binding)
            action == "oauth" -> ctx.put("provider_id", provider)
            scope == "admin.user.manage" -> ctx.put("action", action)
        }
        return ctx
    }

    override fun body(): JSONObject? {
        if (method == "DELETE") return null
        if (route == "api/user/manage") return JSONObject().put("id", id).put("action", action)
        val payload = JSONObject().put("username", fields.getString("username")).put("display_name", fields.text("display_name"))
        if (fields.text("password").isNotEmpty()) payload.put("password", fields.getString("password"))
        if (action == "create") payload.put("role", 10)
        else payload.put("id", id).put("group", fields.getString("group")).put("remark", fields.text("remark"))
        fields.optJSONObject("admin_permissions")?.let { payload.put("admin_permissions", it) }
        return payload
    }
}

internal suspend fun Management.permissionCatalog(): List<JSONObject> {
    require(area == USERS)
    return call("api/authz/catalog", alsoAllowed = { it.root }).getJSONObject("data").getJSONArray("resources").objects()
        .onEach { it.getJSONArray("actions").objects() }
}

internal suspend fun Management.providers(user: JSONObject): List<JSONObject> {
    require(area == USERS)
    return call("api/user/${user.recordId()}/oauth/bindings").optJSONArray("data").objects()
}

internal suspend fun Management.subscriptions(user: JSONObject): List<JSONObject> {
    require(area == USERS)
    return call("api/subscription/admin/users/${user.recordId()}/subscriptions").optJSONArray("data").objects()
        .map { it.getJSONObject("subscription").apply { recordId() } }
}

internal suspend fun Management.endSubscription(row: JSONObject, remove: Boolean) {
    require(area == USERS)
    val route = "api/subscription/admin/user_subscriptions/${row.recordId()}"
    if (remove) call(route, "DELETE") else call("$route/invalidate", "POST")
}

internal suspend fun Management.resetSubscriptions(plan: Long, user: Long?, advance: Boolean) {
    require(plan > 0 && ((user == null && area == PLANS) || (user != null && user > 0 && area == USERS)))
    val target = if (user != null) "users/$user" else "plans/$plan"
    call("api/subscription/admin/$target/subscriptions/reset", "POST", body = JSONObject().put("plan_id", plan).put("advance_reset_time", advance))
}

internal suspend fun Management.channelTest(row: JSONObject, model: String, stream: Boolean): Double {
    require(area == CHANNELS)
    val reply = call("api/channel/test/${row.recordId()}", params = mapOf("model" to model.trim(), "stream" to stream.toString()), channelAction = "operate")
    return reply.getDouble("time")
}

internal suspend fun Management.channelBalance(row: JSONObject): Double {
    require(area == CHANNELS)
    return call("api/channel/update_balance/${row.recordId()}", channelAction = "operate").getDouble("balance")
}

internal suspend fun Management.upstreamModels(row: JSONObject): List<String> {
    require(area == CHANNELS)
    return call("api/channel/fetch_models/${row.recordId()}", channelAction = "operate").getJSONArray("data").strings().distinct()
}

internal suspend fun Management.copyChannel(row: JSONObject) {
    require(area == CHANNELS)
    call("api/channel/copy/${row.recordId()}", "POST", channelAction = "sensitive_write")
}

internal suspend fun Management.channelKeys(row: JSONObject, page: Int): Page {
    require(area == CHANNELS && page > 0)
    val request = JSONObject().put("action", "get_key_status").put("channel_id", row.recordId()).put("page", page).put("page_size", PAGE_SIZE)
    val data = call("api/channel/multi_key/manage", "POST", body = request, channelAction = "operate").getJSONObject("data")
    return Page(data.optJSONArray("keys").objects().map {
        val index = it.getInt("index")
        require(index >= 0)
        JSONObject().put("index", index).put("status", it.getInt("status"))
    }, data.getInt("total"))
}

internal suspend fun Management.changeKey(row: JSONObject, index: Int?, operation: String) {
    require(area == CHANNELS)
    if (index == null) require(operation in listOf("enable_all_keys", "disable_all_keys", "delete_disabled_keys"))
    else require(index >= 0 && operation in listOf("enable_key", "disable_key", "delete_key"))
    val body = JSONObject().put("channel_id", row.recordId()).put("action", operation)
    if (index != null) body.put("key_index", index)
    call("api/channel/multi_key/manage", "POST", body = body, channelAction = "operate",
        alsoAllowed = { !operation.startsWith("delete_") || it.can("channel", "sensitive_write") })
}

internal suspend fun Management.batch(ids: Set<Long>, action: String, tag: String = "", removeChannels: Boolean = false, removePricing: Boolean = false): Int? {
    require(ids.size in 1..1000 && ids.all { it > 0 })
    val body = JSONObject().put("ids", JSONArray(ids.toList()))
    val response = when (area) {
        CHANNELS -> when (action) {
            "enable", "disable" -> call("api/channel/status/batch", "POST", body = body.put("status", if (action == "enable") 1 else 2), channelAction = "operate")
            "tag" -> call("api/channel/batch/tag", "POST", body = body.put("tag", tag.trim()), channelAction = "write")
            "delete" -> call("api/channel/batch", "POST", body = body, channelAction = "sensitive_write")
            else -> throw ApiError(Problem.REQUEST)
        }
        CODES -> { require(action == "delete"); call("api/redemption/batch", "POST", body = body) }
        MODELS -> {
            require(action == "delete")
            call("api/models/delete", "POST", body = JSONObject().put("model_ids", body.getJSONArray("ids"))
                .put("remove_from_channels", removeChannels).put("remove_pricing", removePricing), alsoAllowed = { !removePricing || it.root })
        }
        else -> throw ApiError(Problem.PERMISSION)
    }
    return (response.opt("data") as? Number)?.toInt()
}

internal class SyncPreview(val locale: String, val version: String, val candidates: List<JSONObject>)

internal suspend fun Management.syncPreview(locale: String): SyncPreview {
    require(area == MODELS)
    val preview = call("api/models/sync_upstream/preview", params = mapOf("locale" to locale)).getJSONObject("data")
    val source = preview.getJSONObject("source")
    val candidates = preview.getJSONArray("candidates").objects().filter {
        it.text("kind") in listOf("update", "create") && it.text("record_version").isNotBlank() && it.text("model_name").isNotBlank() &&
            it.optJSONArray("fields").objects().isNotEmpty()
    }.sortedBy { it.text("scope") != "site" }
    return SyncPreview(source.getString("locale"), source.getString("version"), candidates)
}

internal suspend fun Management.syncModels(preview: SyncPreview, selected: Map<String, Set<String>>) {
    require(area == MODELS && selected.isNotEmpty() && preview.version.isNotBlank())
    val selections = JSONArray()
    for (row in preview.candidates) {
        val name = row.getString("model_name")
        val fields = selected[name] ?: continue
        val allowed = row.getJSONArray("fields").objects().map { it.getString("field") }.toSet()
        val create = row.getString("kind") == "create"
        require(fields.isNotEmpty() && allowed.containsAll(fields) && (!create || fields == allowed))
        selections.put(JSONObject().put("model_name", name).put("record_version", row.getString("record_version"))
            .put("create", create).put("fields", JSONArray(fields.toList())))
    }
    require(selections.length() == selected.size)
    call("api/models/sync_upstream", "POST", body = JSONObject().put("locale", preview.locale).put("source_version", preview.version).put("selections", selections))
}

internal suspend fun Management.processingList(): List<JSONObject> {
    require(area == PROCESSING)
    val data = call().getJSONObject("data")
    if (!data.has("instances")) throw ApiError(Problem.RESPONSE)
    return if (data.isNull("instances")) emptyList() else data.getJSONArray("instances").objects()
}

/** The API replaces all instances. Merge into the freshest list and keep every unrelated config intact. */
internal suspend fun Management.changeInstance(row: JSONObject?, fields: JSONObject?, move: Int = 0) {
    require(area == PROCESSING && move in -1..1)
    val list = processingList().toMutableList()
    val item = if (row == null) JSONObject() else {
        val index = list.indexOfFirst { it.text("id") == row.text("id") }
        if (row.text("id").isEmpty() || index < 0) throw ApiError(Problem.CONFLICT)
        val found = list[index]
        val current = JSONObject(found.toString()).apply { remove("config") }
        if (current.toString() != row.toString()) throw ApiError(Problem.CONFLICT)
        if (move != 0) {
            if (index + move !in list.indices) throw ApiError(Problem.CONFLICT)
            list.add(index + move, list.removeAt(index))
        } else if (fields == null) list.removeAt(index)
        found
    }
    if (fields != null) {
        for (key in listOf("name", "plugin", "enabled", "global", "groups", "models", "config")) {
            if (fields.has(key)) item.put(key, fields.get(key))
        }
        if (row == null) list.add(item)
    }
    call(method = "PUT", body = JSONObject().put("instances", JSONArray(list)))
}

internal suspend fun Management.pluginVersions(row: JSONObject): List<JSONObject> {
    require(area == PLUGINS)
    val plugin = safeSegment(row.getJSONObject("meta").getString("key"))
    return call("${area.route}/$plugin/versions").optJSONArray("data").objects().onEach { it.remove("source") }
}

internal suspend fun Management.pluginVersion(row: JSONObject, version: JSONObject, remove: Boolean) {
    require(area == PLUGINS && !version.optBoolean("active"))
    val plugin = safeSegment(row.getJSONObject("meta").getString("key"))
    val number = safeSegment(version.getString("version"))
    if (remove) call("${area.route}/$plugin/versions/$number", "DELETE")
    else call("${area.route}/$plugin/activate", "POST", body = JSONObject().put("version", number))
}

internal suspend fun Management.maintenance(operation: String, before: Long = 0) {
    when (area) {
        NODES -> when (operation) {
            "disk_cache" -> call("api/performance/disk_cache", "DELETE")
            "reset_stats", "gc" -> call("api/performance/$operation", "POST")
            "stale-instances" -> call("api/system-info/stale-instances", "DELETE")
            else -> throw ApiError(Problem.PERMISSION)
        }
        JOBS -> when (operation) {
            "history" -> call("api/system-task/history", "DELETE", mapOf("scope" to "history"))
            "log-cleanup" -> {
                require(before in 1..(System.currentTimeMillis() / 1000 - 86400))
                call("api/system-task/log-cleanup", "POST", mapOf("target_timestamp" to before.toString()))
            }
            else -> throw ApiError(Problem.PERMISSION)
        }
        else -> throw ApiError(Problem.PERMISSION)
    }
}

internal suspend fun Management.vendorOperation(ids: Set<Long>, target: Long, version: String? = null): JSONObject {
    require(area in listOf(MODELS, VENDORS) && ids.size in 1..1000 && ids.all { it > 0 })
    val merge = area == VENDORS
    require(if (merge) target > 0 && target !in ids else target >= 0)
    val body = JSONObject().put("action", if (merge) "merge" else "assign").put("target_vendor_id", target)
        .put(if (merge) "vendor_ids" else "model_ids", JSONArray(ids.sorted()))
    if (version != null) {
        require(version.isNotBlank())
        body.put("expected_version", version)
    }
    val path = if (version == null) "api/vendors/operations/preview" else "api/vendors/operations"
    return call(path, "POST", body = body).getJSONObject("data")
}

internal suspend fun Management.reorder(id: Long, target: Long, position: String, revision: String? = null): JSONObject {
    require(area == CHANNELS && id > 0 && target > 0 && target != id && position in listOf("before", "after", "same"))
    val version = revision ?: call("api/channel/priority/order", channelAction = "write").getJSONObject("data").getString("revision")
    require(version.isNotBlank())
    val body = JSONObject().put("id", id).put("target_id", target).put("position", position).put("revision", version).put("preview", revision == null)
    val result = call("api/channel/priority/reorder", "POST", body = body, channelAction = "write").getJSONObject("data")
    return result.put("expected_revision", version)
}

internal fun JSONObject.prefillItems(): List<String> {
    val raw = text("items")
    return if (raw.trimStart().startsWith("[")) runCatching { JSONArray(raw).strings() }.getOrDefault(emptyList())
        else raw.split(',', '\n').map(String::trim).filter(String::isNotEmpty)
}

internal fun Area.filterKeys(): Set<String> = when (this) {
    CHANNELS -> setOf("type", "status", "group", "model", "sort_by", "sort_order")
    USERS -> setOf("role", "status", "group", "sort_by", "sort_order")
    MODELS -> setOf("vendor", "status", "sync_official", "include_channel_models", "square_state")
    LOGS -> setOf("username", "type", "channel", "group", "token_name", "request_id", "upstream_request_id", "start_timestamp", "end_timestamp")
    AUDIT -> setOf("category", "success", "request_id", "start_timestamp", "end_timestamp")
    TASKS -> setOf("channel_id", "platform", "action", "status", "start_timestamp", "end_timestamp")
    DRAWINGS -> setOf("channel_id", "start_timestamp", "end_timestamp")
    else -> emptySet()
}
