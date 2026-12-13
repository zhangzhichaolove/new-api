package peak.chao.newapi.data

import org.json.JSONArray
import org.json.JSONObject

private val syncRatios = mapOf(
    "model_ratio" to "ModelRatio", "completion_ratio" to "CompletionRatio", "cache_ratio" to "CacheRatio",
    "create_cache_ratio" to "CreateCacheRatio", "image_ratio" to "ImageRatio", "audio_ratio" to "AudioRatio",
    "audio_completion_ratio" to "AudioCompletionRatio",
)

internal class PriceCandidate(val name: String, val original: JSONObject, val change: JSONObject)

/** The upstream endpoint uses snake_case. The option endpoint expects the deployment's pricing keys. */
private fun importPrice(source: JSONObject, current: JSONObject): JSONObject {
    val pricing = JSONObject()
    val variants = "billing_setting.plugin_billing_expr"
    if (current.has(variants)) pricing.put(variants, current.get(variants))
    if (source.text("billing_mode") == "tiered_expr") {
        val expression = source.text("billing_expr")
        if (expression.isBlank()) throw ApiError(Problem.RESPONSE)
        return pricing.put("billing_setting.billing_mode", "tiered_expr").put("billing_setting.billing_expr", expression)
    }
    pricing.put("billing_setting.billing_mode", "ratio")
    val fields = if (source.has("model_price")) mapOf("model_price" to "ModelPrice") else syncRatios
    if (source.isNull("model_price") && source.isNull("model_ratio")) throw ApiError(Problem.RESPONSE)
    for ((key, target) in fields) {
        if (!source.has(key)) continue
        val number = source.opt(key) as? Number ?: throw ApiError(Problem.RESPONSE)
        val value = number.toDouble()
        if (!value.isFinite() || value < 0 || (value == 0.0 && number.toString().toBigDecimalOrNull()?.signum() != 0)) throw ApiError(Problem.RESPONSE)
        pricing.put(target, number)
    }
    return pricing
}

internal suspend fun Management.comparePrices(channel: JSONObject): List<PriceCandidate> {
    require(area == Area.PRICES)
    val id = channel.getLong("id")
    val endpoint = when (id) {
        -100L -> "/llm-metadata/api/newapi/ratio_config-v1-base.json"
        -101L -> "/api.json"
        else -> { require(id > 0); if (channel.optInt("type") == 20) "openrouter" else "/api/pricing" }
    }
    val source = JSONObject().put("id", id).put("name", channel.getString("name"))
        .put("base_url", channel.getString("base_url")).put("endpoint", endpoint)
    // Snapshot before the upstream request. Never replace the baseline on a conflict.
    val snapshot = call().getJSONObject("data")
    val entries = snapshot.getJSONArray("entries").objects().associateBy { it.text("model_name") }
    val request = JSONObject().put("upstreams", JSONArray().put(source)).put("timeout", 10).put("include_unchanged", false)
    val data = call("api/ratio_sync/fetch", "POST", body = request).getJSONObject("data")
    val result = data.getJSONArray("test_results").objects().singleOrNull() ?: throw ApiError(Problem.RESPONSE)
    if (result.text("status") != "success") throw ApiError(Problem.REQUEST)
    val prices = data.getJSONObject("prices")
    return prices.keys().asSequence().sorted().map { name ->
        val item = entries[name]
        val version = item?.getString("version") ?: snapshot.getString("empty_version")
        if (name.isBlank() || version.isBlank()) throw ApiError(Problem.RESPONSE)
        val candidate = prices.getJSONObject(name).getJSONObject("upstreams").getJSONObject(result.getString("name"))
        val draft = importPrice(candidate, item?.optJSONObject("configured") ?: JSONObject())
        PriceCandidate(name, item?.optJSONObject("effective") ?: JSONObject(),
            JSONObject().put("model_name", name).put("expected_version", version).put("pricing", draft))
    }.toList()
}

internal suspend fun Management.applyPrices(candidates: List<PriceCandidate>) {
    require(area == Area.PRICES && candidates.isNotEmpty() && candidates.distinctBy { it.name }.size == candidates.size)
    val reply = call(method = "PATCH", body = JSONObject().put("changes", JSONArray(candidates.map { it.change })))
    val updated = reply.getJSONObject("data").getJSONArray("updated_models").strings()
    if (updated.toSet() != candidates.map { it.name }.toSet()) throw ApiError(Problem.RESPONSE)
}
