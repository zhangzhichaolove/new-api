package peak.chao.newapi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import java.math.BigDecimal

@Composable internal fun DataHeader(label: Int, back: () -> Unit, refresh: () -> Unit, extra: @Composable RowScope.() -> Unit = {}) {
    Header(str(label), back) {
        IconButton(onClick = refresh) { Icon(Icons.Rounded.Refresh, str(R.string.refresh)) }
        extra()
    }
}

@Composable internal fun Picker(label: String, selected: String, choices: Map<String, String>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, shape = fieldShape, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("$label · ${choices[selected] ?: selected}", Modifier.weight(1f, fill = false))
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(expanded, { expanded = false }, Modifier.heightIn(max = 320.dp)) {
            choices.forEach { (value, title) ->
                DropdownMenuItem(text = { Text(title) }, onClick = { expanded = false; change(value) })
            }
        }
    }
}

@Composable internal fun ModelMarket(api: Gateway, site: Site, back: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    DataHeader(R.string.market, back, { revision++ })
    Fetch(revision, fetch = { api.catalog(site) }) { catalog ->
        val selected = group.takeIf { it in catalog.groups }.orEmpty()
        val order = listOf("recommended", "requests", "tokens")[sort]
        var detail by remember { mutableStateOf<JSONObject?>(null) }
        val rows by produceState<List<JSONObject>?>(null, catalog, Triple(query, selected, order)) {
            value = withContext(Dispatchers.Default) { catalog.results(query, selected, order) }
        }
        key(query, selected, order) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    SearchField(str(R.string.find_catalog), query) { query = it }
                    Spacer(Modifier.height(12.dp))
                    Choices(listOf(str(R.string.recommended), str(R.string.requests), str(R.string.tokens)), sort) { sort = it }
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            Picker(str(R.string.group), selected, mapOf("" to str(R.string.all)) + catalog.groups.associateWith { it }) { group = it }
                        }
                        Text(str(R.string.model_count, rows?.size ?: 0), style = type.labelLarge, color = colors.onSurfaceVariant)
                    }
                }
                if (rows == null) item { Loading() }
                else if (rows.isNullOrEmpty()) item { Empty(str(R.string.no_matches)) }
                items(rows.orEmpty()) { row ->
                    val vendor = catalog.vendors[row.optInt("vendor_id")].orEmpty()
                    val modes = row.optJSONArray("supported_endpoint_types").strings().joinToString(" · ")
                    Panel(Modifier.clickable { detail = row }) {
                        Entry(Icons.Rounded.Widgets, row.text("model_name"), listOf(vendor, modes).filter(String::isNotBlank).joinToString(" · "))
                        Text(publicPrice(row, selected, catalog.ratios.text(selected)), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), style = type.bodyMedium, color = colors.primary)
                    }
                }
            }
        }
        detail?.let { row ->
            InfoDialog(row.text("model_name"), { detail = null }) {
                val description = row.text("description")
                if (description.isNotBlank()) Text(description, style = type.bodyMedium)
                PairLine(str(R.string.vendor), catalog.vendors[row.optInt("vendor_id")].orEmpty())
                PairLine(str(R.string.tags), row.text("tags"))
                PairLine(str(R.string.endpoint), row.optJSONArray("supported_endpoint_types").strings().joinToString())
                PairLine(str(R.string.base_price), publicPrice(row))
                if (row.text("billing_expr").isNotBlank()) Text(row.text("billing_expr"), style = type.bodyMedium)
                row.optJSONArray("billing_plugin_variants").objects().forEach { PairLine(it.text("plugin_name"), it.text("billing_expr")) }
                row.optJSONArray("enable_groups").strings().forEach { name ->
                    val ratio = catalog.ratios.text(name)
                    PairLine(name, if (ratio.isEmpty()) str(R.string.enabled) else "× $ratio")
                }
            }
        }
    }
}

private fun String.priceNumber(): BigDecimal? = takeIf { it.length <= 48 }?.toBigDecimalOrNull()
    ?.takeIf { it.signum() >= 0 && it.scale() in -32..32 }

@Composable private fun publicPrice(row: JSONObject, group: String = "", multiplier: String = ""): String {
    if (row.text("billing_expr").isNotBlank() || (row.optJSONArray("billing_plugin_variants")?.length() ?: 0) > 0)
        return str(R.string.dynamic_price)
    val rate = if (group.isNotBlank()) multiplier.priceNumber() else null
    if (row.optInt("quota_type") == 1) {
        val price = row.text("model_price").priceNumber() ?: return "—"
        if (rate == null) return str(R.string.call_price, price.stripTrailingZeros().toPlainString())
        return str(R.string.group_call_price, group, price.multiply(rate).stripTrailingZeros().toPlainString())
    }
    val ratio = row.text("model_ratio").priceNumber() ?: return "—"
    val input = ratio.multiply(BigDecimal(2)).multiply(rate ?: BigDecimal.ONE)
    val output = row.text("completion_ratio").priceNumber()?.multiply(input)?.stripTrailingZeros()?.toPlainString() ?: "—"
    val price = input.stripTrailingZeros().toPlainString()
    return if (rate == null) str(R.string.token_price, price, output) else str(R.string.group_token_price, group, price, output)
}

@Composable internal fun InfoDialog(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title, maxLines = 3) }, text = {
        SelectionContainer { Column(Modifier.verticalScroll(rememberScrollState()), content = body) }
    }, confirmButton = { TextButton(onClick = close) { Text(str(R.string.close)) } })
}

@Composable internal fun ModelMonitor(api: Gateway, site: Site, back: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    DataHeader(R.string.monitor, back, { revision++ })
    Fetch(revision, fetch = { api.monitor(site) }) { data ->
        val summary = data.optJSONObject("summary") ?: JSONObject()
        val rows = remember(data, query, filter) { data.optJSONArray("models").objects().filter {
            it.text("model_name").contains(query, true) && (filter == 0 || it.text("status") in listOf("degraded", "error"))
        } }
        var detail by remember { mutableStateOf<JSONObject?>(null) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Panel {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(str(R.string.health_total, summary.optInt("healthy_count"), summary.optInt("total_models")), style = type.titleLarge)
                        Text(str(R.string.health_window, summary.optInt("window_hours"), dateTime(summary.optLong("last_refresh_at"), "HH:mm")),
                            style = type.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }
            }
            item {
                SearchField(str(R.string.search_model), query) { query = it }
                Spacer(Modifier.height(12.dp))
                Choices(listOf(str(R.string.all), str(R.string.issues)), filter) { filter = it }
            }
            if (rows.isEmpty()) item { Empty(str(R.string.no_matches)) }
            items(rows) { row ->
                val status = row.text("status")
                val timeline = row.optJSONArray("timeline").objects()
                Panel(Modifier.clickable { detail = row }) {
                    Entry(Icons.Rounded.MonitorHeart, row.text("model_name"), str(R.string.request_total, number(row.optLong("total_requests"))),
                        monitorStatus(row), good = status == "healthy", warning = status == "error")
                    if (timeline.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (slot in timeline) {
                            val tint = when (slot.text("status")) {
                                "healthy" -> colors.secondary; "error" -> colors.error; "degraded" -> colors.primary; else -> colors.outlineVariant
                            }
                            Box(Modifier.weight(1f).height(18.dp).background(tint, RoundedCornerShape(3.dp)))
                        }
                    }
                }
            }
        }
        detail?.let { row ->
            InfoDialog(row.text("model_name"), { detail = null }) {
                PairLine(str(R.string.status), monitorStatus(row))
                PairLine(str(R.string.success_count), number(row.optLong("success_count")))
                PairLine(str(R.string.error), number(row.optLong("error_count")))
                row.optJSONArray("timeline").objects().asReversed().forEach { slot ->
                    PairLine(dateTime(slot.optLong("start_time"), "MM-dd HH:mm"), monitorStatus(slot))
                }
            }
        }
    }
}

@Composable private fun monitorStatus(item: JSONObject): String {
    val label = when (item.text("status")) {
        "healthy" -> R.string.healthy; "degraded" -> R.string.degraded; "error" -> R.string.error
        else -> return str(R.string.no_data)
    }
    return str(label) + " · " + "%.2f%%".format(item.optDouble("success_rate", 0.0))
}
