package peak.chao.newapi.data

import org.json.JSONArray
import org.json.JSONObject

internal suspend fun Management.channelFleet(operation: String): JSONObject {
    require(area == Area.CHANNELS)
    val response = when (operation) {
        "test", "update_balance" -> call("api/channel/$operation", channelAction = "operate")
        "detect_all" -> call("api/channel/upstream_updates/detect_all", "POST", channelAction = "operate")
        "apply_all" -> call("api/channel/upstream_updates/apply_all", "POST", channelAction = "write")
        "disabled" -> return JSONObject().put("count", call("api/channel/disabled", "DELETE", channelAction = "sensitive_write").getInt("data"))
        else -> throw ApiError(Problem.REQUEST)
    }
    return response.getJSONObject("data")
}

internal suspend fun Management.changeTag(tag: String, command: String, fields: Map<String, String> = emptyMap()) {
    require(area == Area.CHANNELS && tag.isNotBlank())
    val body = JSONObject().put("tag", tag.trim())
    if (command in listOf("enabled", "disabled")) {
        call("api/channel/tag/$command", "POST", body = body, channelAction = "operate")
        return
    }
    require(command == "edit")
    for ((key, value) in fields) {
        if (value.isBlank()) continue
        when (key) {
            "weight" -> body.put(key, value.toLong().also { require(it >= 0) })
            "priority" -> body.put(key, value.toLong())
            "new_tag", "models", "groups", "model_mapping", "header_override", "param_override" -> body.put(key, value.trim())
            else -> throw ApiError(Problem.REQUEST)
        }
    }
    require(body.length() > 1)
    val sensitive = body.has("header_override") || body.has("param_override")
    call("api/channel/tag", "PUT", body = body, channelAction = "write", alsoAllowed = { !sensitive || it.can("channel", "sensitive_write") })
}

internal suspend fun Management.detectModels(row: JSONObject): JSONObject {
    require(area == Area.CHANNELS)
    val id = row.recordId()
    val data = call("api/channel/upstream_updates/detect", "POST", body = JSONObject().put("id", id), channelAction = "operate").getJSONObject("data")
    if (data.optLong("channel_id") != id) throw ApiError(Problem.RESPONSE)
    return data
}

internal suspend fun Management.applyModels(row: JSONObject, preview: JSONObject, additions: Set<String>, removals: Set<String>, ignore: Boolean) {
    require(area == Area.CHANNELS && preview.optLong("channel_id") == row.recordId())
    require((additions.isNotEmpty() || removals.isNotEmpty()) && (!ignore || removals.isEmpty()))
    require(preview.optJSONArray("add_models").strings().containsAll(additions) && preview.optJSONArray("remove_models").strings().containsAll(removals))
    val body = JSONObject().put("id", row.recordId()).put("remove_models", JSONArray(removals.toList()))
        .put("ignore_models", if (ignore) JSONArray(additions.toList()) else JSONArray())
        .put("add_models", if (ignore) JSONArray() else JSONArray(additions.toList()))
    call("api/channel/upstream_updates/apply", "POST", body = body, channelAction = "write")
}

internal suspend fun Management.providerAction(row: JSONObject, command: String, model: String = ""): JSONObject {
    require(area == Area.CHANNELS)
    val id = row.recordId()
    val path = "api/channel/$id"
    val response = when (row.optInt("type")) {
        4 -> when (command) {
            "version" -> call("api/channel/ollama/version/$id", channelAction = "sensitive_write")
            "pull", "delete" -> {
                require(model.isNotBlank())
                call("api/channel/ollama/$command", if (command == "delete") "DELETE" else "POST",
                    body = JSONObject().put("channel_id", id).put("model_name", model.trim()), channelAction = "sensitive_write")
            }
            else -> throw ApiError(Problem.REQUEST)
        }
        57 -> when (command) {
            "usage", "usage/reset-credits" -> call("$path/codex/$command")
            "usage/reset" -> call("$path/codex/usage/reset", "POST", channelAction = "operate")
            "refresh" -> call("$path/codex/refresh", "POST", channelAction = "sensitive_write")
            else -> throw ApiError(Problem.REQUEST)
        }
        62, 63 -> {
            require(command == "status")
            call("$path/${if (row.optInt("type") == 62) "vllm" else "sglang"}/status")
        }
        else -> throw ApiError(Problem.REQUEST)
    }
    val data = response.optJSONObject("data") ?: return JSONObject()
    // Never return credentials or raw upstream payloads to a generic result view.
    val summary = JSONObject()
    for (name in listOf("version", "sampled_at", "models", "endpoints", "plan_type", "rate_limit", "credits", "remaining", "reset_credits", "available")) {
        if (!data.isNull(name)) summary.put(name, data.get(name))
    }
    return summary
}

internal fun JSONObject.changesBindings(original: JSONObject?): Boolean {
    val type = optInt("type", original?.optInt("type") ?: 0)
    if (type != original?.optInt("type") && (type == 61 || original?.optInt("type") == 61)) return true
    if (!has("setting")) return false
    val before = original?.config("setting")
    val after = config("setting")
    if (after == null && text("setting").isNotBlank()) throw ApiError(Problem.REQUEST)
    if (after?.text("task_plugin_key").orEmpty() != before?.text("task_plugin_key").orEmpty()) return true
    return listOf("request_plugins", "task_extend_plugin_keys").any { key ->
        after?.optJSONArray(key).strings() != before?.optJSONArray(key).strings()
    }
}

internal fun Map<String, String>.channelJson(key: String): JSONObject? {
    val raw = get(key).orEmpty()
    return if (raw.isBlank()) JSONObject() else runCatching { JSONObject(raw) }.getOrNull()
}

internal fun MutableMap<String, String>.changeProvider(type: String, plugin: JSONObject? = null) {
    val before = get("type")
    val setting = channelJson("setting") ?: return
    val other = channelJson("settings") ?: return
    if (before == "61" && (type != "61" || plugin?.text("key") != setting.text("task_plugin_key"))) {
        setting.remove("task_plugin_key")
        other.remove("plugin_config")
        other.remove("plugin_routes")
        put("settings", other.toString())
    }
    if (before == "60" && type != "60") setting.remove("task_extend_plugin_keys")
    if (type == "61" && plugin != null) {
        setting.put("task_plugin_key", plugin.getString("key"))
        if (get("models").isNullOrBlank()) put("models", plugin.optJSONArray("models").strings().joinToString(","))
        if (get("name").isNullOrBlank()) put("name", plugin.text("name"))
    }
    put("type", type)
    put("setting", setting.toString())
}

internal suspend fun Management.draftModels(fields: Map<String, String>): List<String> {
    require(area == Area.CHANNELS)
    val type = fields.getValue("type").toInt()
    val setting = requireNotNull(fields.channelJson("setting"))
    val body = JSONObject().put("type", type).put("base_url", fields["base_url"].orEmpty().trim())
        .put("key", fields.getValue("key").lineSequence().first().trim()).put("header_override", fields["header_override"].orEmpty())
        .put("proxy", setting.text("proxy"))
    if (type == 61) body.put("task_plugin_key", setting.getString("task_plugin_key"))
    if (type == 58) body.put("advanced_custom", fields.channelJson("settings")?.text("advanced_custom"))
    return call("api/channel/fetch_models", "POST", body = body, channelAction = "sensitive_write",
        alsoAllowed = { type != 61 || it.can("task_plugin", "bind") }).optJSONArray("data").strings()
}
