package peak.chao.newapi.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else
    List(length()) { optString(it) }.filter { it.isNotBlank() && it != "null" }

internal fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

internal class Catalog(json: JSONObject) {
    val vendors = json.optJSONArray("vendors").objects().associate { it.optInt("id") to it.text("name") }
    val ratios = json.optJSONObject("group_ratio") ?: JSONObject()
    private val order = json.optJSONObject("model_order")
    private val rows = json.getJSONArray("data").objects().onEach { it.optJSONArray("billing_plugin_variants").objects() }
    val groups = (rows.flatMap { it.optJSONArray("enable_groups").strings() } + ratios.keys().asSequence().toList())
        .filter { it != "all" }.distinct().sorted()

    fun results(query: String, group: String, sort: String): List<JSONObject> {
        val rank = order?.optJSONArray(sort).strings().withIndex().associate { it.value to it.index }
        return rows.filter { row ->
            val groups = row.optJSONArray("enable_groups").strings()
            (group.isEmpty() || group in groups || "all" in groups) && (query.isBlank() ||
                row.text("model_name").contains(query, true) || row.text("tags").contains(query, true) ||
                vendors[row.optInt("vendor_id")]?.contains(query, true) == true)
        }.sortedWith(compareBy({ rank[it.text("model_name")] ?: Int.MAX_VALUE }, { it.text("model_name") }))
    }
}

internal suspend fun Gateway.catalog(site: Site) = withContext(Dispatchers.Default) {
    Catalog(authorized("api/pricing") { site.navigation.visible("pricing", it) })
}

internal suspend fun Gateway.monitor(site: Site): JSONObject =
    authorized("api/monitor/stats") { site.navigation.visible("modelMonitor", it) }.getJSONObject("data").also { data ->
        data.getJSONObject("summary")
        data.optJSONArray("models").objects().forEach { it.optJSONArray("timeline").objects() }
    }
