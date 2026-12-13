package peak.chao.newapi.data

import org.json.JSONArray
import org.json.JSONObject
import peak.chao.newapi.data.Area.*

internal suspend fun Management.pluginOptions(): List<JSONObject> {
    require(area == CHANNELS || area == PROCESSING)
    return call("api/task_plugin_options", alsoAllowed = { it.can("task_plugin", "bind") })
        .optJSONArray("data").objects().filter { it.text("key").isNotBlank() }
}

internal suspend fun Management.channelInstances(): Map<String, String> {
    require(area == CHANNELS)
    return call("api/request_plugin/instances", alsoAllowed = { it.can("task_plugin", "bind") })
        .getJSONObject("data").optJSONArray("instances").objects().filter { it.text("id").isNotBlank() }
        .associate { it.text("id") to it.text("name") }
}

internal const val SOURCE_LIMIT = 2 * 1024 * 1024
internal suspend fun Management.installSource(source: String, remark: String): JSONObject {
    require(area == PLUGINS && source.isNotBlank() && source.toByteArray().size <= SOURCE_LIMIT && '\u0000' !in source)
    val payload = JSONObject().put("source", source).put("remark", remark.trim())
    return call(method = "POST", body = payload).getJSONObject("data")
}

internal data class PluginSource(val name: String, val index: String)
internal suspend fun Management.sources(): List<PluginSource> {
    require(area == PLUGINS)
    val reply = call("${area.route}/marketplace/sources")
    if (!reply.has("data")) throw ApiError(Problem.RESPONSE)
    if (reply.isNull("data")) return emptyList()
    return reply.getJSONArray("data").objects().map { PluginSource(it.getString("name"), it.getString("index_url")) }
}

internal suspend fun Management.updateSources(before: List<PluginSource>, next: List<PluginSource>) {
    require(area == PLUGINS && next.distinctBy { it.index }.size == next.size)
    val rows = JSONArray()
    for (source in next) {
        require(source.name.isNotBlank() && (source in before || validHttpsEndpoint(source.index)))
        rows.put(JSONObject().put("name", source.name).put("index_url", source.index))
    }
    if (sources() != before) throw ApiError(Problem.CONFLICT)
    call("${area.route}/marketplace/sources", "PUT", body = JSONObject().put("sources", rows))
}

internal val pluginHooks = listOf("resolveRequest", "buildSubmitRequest", "parseSubmitResponse", "extractUsage",
    "extractUsageOnSubmit", "extractUsageOnComplete", "buildQueryRequest", "parseTaskResult", "buildBatchQueryRequest",
    "parseBatchResult", "buildContentRequest", "renderers.openai_video")

internal suspend fun Management.tryPlugin(row: JSONObject, selection: String, args: JSONArray): String {
    require(area == PLUGINS && selection in pluginHooks)
    val plugin = safeSegment(row.getJSONObject("meta").getString("key"))
    val payload = JSONObject().put("hook", selection.substringBefore('.')).put("args", args)
    if ('.' in selection) payload.put("member", selection.substringAfter('.'))
    return call("${area.route}/$plugin/dryrun", "POST", body = payload).get("data").toString()
}

internal suspend fun Management.tryProcessing(format: String, model: String, group: String, channel: Long?, body: JSONObject, reply: String): JSONObject {
    require(area == PROCESSING && model.isNotBlank() && (channel == null || channel > 0))
    val path = when (format) {
        "openai" -> "/v1/chat/completions"
        "openai_responses" -> "/v1/responses"
        "claude" -> "/v1/messages"
        "gemini" -> "/v1beta/models/$model:generateContent"
        else -> throw ApiError(Problem.REQUEST)
    }
    val payload = JSONObject().put("format", format).put("path", path).put("model", model).put("group", group)
        .put("channel_id", channel).put("body", body)
    if (reply.isNotBlank()) payload.put("reply", reply)
    return call("api/request_plugin/dry_run", "POST", body = payload).getJSONObject("data")
}
