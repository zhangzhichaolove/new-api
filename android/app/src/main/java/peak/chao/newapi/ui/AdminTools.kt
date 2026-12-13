package peak.chao.newapi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import peak.chao.newapi.data.Area.*

@Composable internal fun ToolButton(title: String, danger: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    OutlinedButton(onClick = click, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = fieldShape) {
        Text(title, color = if (danger && enabled) colors.error else LocalContentColor.current)
    }
}

@Composable internal fun Disclosure(title: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Panel {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), shape = fieldShape) {
            Text(title, Modifier.weight(1f), style = type.titleMedium, color = colors.onSurface)
            Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        if (expanded) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable internal fun AdminListTools(service: Management, user: Account, action: ActionState, selecting: Boolean,
                                       checked: Map<Long, String>, select: (Boolean) -> Unit, sync: () -> Unit) {
    val area = service.area
    val resources = LocalResources.current
    if (area == PRICES) PriceSync(service, action)
    if (area == NODES) ServerFiles(service, action)
    if (area !in listOf(CHANNELS, CODES, MODELS, VENDORS)) {
        SystemTools(service, action)
        return
    }
    val operate = user.can("channel", "operate")
    val write = user.can("channel", "write")
    val remove = area != CHANNELS || user.can("channel", "sensitive_write")
    if (area == CHANNELS && !operate && !write && !remove) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ select(!selecting) }, Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text(str(if (selecting) R.string.cancel else R.string.batch))
        }
        if (!selecting) when (area) {
            MODELS -> OutlinedButton(sync, Modifier.weight(1.5f).heightIn(min = 48.dp)) { Text(str(R.string.sync_models)) }
            CODES -> {
                val title = str(R.string.clean_codes)
                val message = str(R.string.clean_codes_hint)
                TextButton({ action.ask(title, message, true) { service.call("api/redemption/invalid", "DELETE") } }, Modifier.weight(1.5f)) {
                    Text(title, color = colors.error)
                }
            }
            CHANNELS -> if (operate) {
                val title = str(R.string.repair)
                val message = str(R.string.repair_hint)
                TextButton({ action.ask(title, message) {
                    val result = service.call("api/channel/fix", "POST", channelAction = "operate").getJSONObject("data")
                    val count = result.getInt("success")
                    action.notice = resources.getString(R.string.batch_count, count, count + result.getInt("fails"))
                } }, Modifier.weight(1.5f)) { Text(title) }
            }
            else -> Unit
        }
    }
    if (!selecting) {
        if (area == CHANNELS) ChannelFleetTools(service, user, action)
        if (area == MODELS) ModelUsage(service)
        return
    }
    FormPanel {
        var tag by remember { mutableStateOf("") }
        val labels = buildMap {
            if (area == CHANNELS && operate) { put("enable", str(R.string.enable)); put("disable", str(R.string.disable)) }
            if (area == CHANNELS && write) put("tag", str(R.string.batch_tag))
            if (area == MODELS || area == VENDORS) put("vendor", str(if (area == VENDORS) R.string.merge_vendor else R.string.batch_assign))
            if (remove && area != VENDORS) put("delete", str(R.string.delete))
        }
        var mode by remember(labels) { mutableStateOf(labels.keys.first()) }
        val count = str(R.string.selected_count, checked.size)
        val title = labels.getValue(mode)
        Text(count, style = type.titleMedium)
        if (labels.size > 1) Picker(str(R.string.field_action), mode, labels) { mode = it }
        if (mode == "vendor") {
            VendorSelection(service, checked.keys.toSet(), title, action)
            return@FormPanel
        }
        if (mode == "tag") FormInput(str(R.string.tags), tag, "batch_tag") { tag = it }
        var removeChannels by remember(mode) { mutableStateOf(false) }
        var removePricing by remember(mode) { mutableStateOf(false) }
        if (area == MODELS && mode == "delete") {
            ToggleLine(str(R.string.remove_channels), removeChannels) { removeChannels = it }
            if (user.root) ToggleLine(str(R.string.remove_pricing), removePricing) { removePricing = it }
        }
        val impact = (if (removeChannels) "\n" + str(R.string.remove_channels) else "") +
            (if (removePricing) "\n" + str(R.string.remove_pricing) else "")
        val detail = checked.entries.take(6).joinToString("\n") { "#${it.key}  ${it.value}" } + if (checked.size > 6) "\n…" else ""
        val question = if (mode == "delete") str(R.string.confirm_removal, count) else str(R.string.confirm_action, title, count)
        ToolButton(title, mode == "delete", checked.size in 1..1000 && (mode != "tag" || tag.isNotBlank())) {
            val ids = checked.keys.toSet()
            action.ask(title, "$question\n$detail$impact" + if (mode == "tag") "\n→ $tag" else "", mode in listOf("delete", "disable")) {
                val changed = service.batch(ids, mode, tag, removeChannels, removePricing)
                if (changed != null) action.notice = resources.getString(R.string.batch_count, changed, ids.size)
            }
        }
    }
}

@Composable internal fun ModelSyncScreen(service: Management, action: ActionState) {
    val language = LocalConfiguration.current.locales[0].language.takeIf { it == "zh" || it == "ja" } ?: "en"
    Fetch(language, fetch = { service.syncPreview(language) }) { preview ->
        val changes = remember(preview) { mutableStateMapOf<String, Set<String>>() }
        var query by remember { mutableStateOf("") }
        val rows = remember(preview, query) { preview.candidates.filter { it.text("model_name").contains(query, true) } }
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SearchField(str(R.string.search_model), query) { query = it }
            Text(str(R.string.sync_hint), style = type.bodySmall, color = colors.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (rows.isEmpty()) item { Empty(str(R.string.sync_empty)) }
                items(rows) { row ->
                    val name = row.text("model_name")
                    val fields = row.optJSONArray("fields").objects()
                    val keys = fields.map { it.text("field") }.toSet()
                    val create = row.text("kind") == "create"
                    val selected = changes[name].orEmpty()
                    FormPanel {
                        ToggleLine(name, selected.isNotEmpty()) { if (it) changes[name] = keys else changes.remove(name) }
                        Text(str(if (create) R.string.create else R.string.update_record), style = type.labelLarge, color = colors.primary)
                        for (field in fields) {
                            val key = field.text("field")
                            val value = field.text("upstream").ifBlank { "—" }
                            if (create) PairLine(fieldLabel(key), value) else {
                                ToggleLine(fieldLabel(key), key in selected) { on ->
                                    val updated = if (on) selected + key else selected - key
                                    if (updated.isEmpty()) changes.remove(name) else changes[name] = updated
                                }
                                Text("${field.text("local").ifBlank { "—" }} → $value", style = type.bodyMedium)
                            }
                        }
                    }
                }
            }
            val label = str(R.string.sync_apply)
            val count = str(R.string.selected_count, changes.size)
            val message = str(R.string.confirm_change, count)
            Primary("$label · ${changes.size}", action.busy, changes.isNotEmpty()) {
                val selected = changes.toMap()
                action.ask(label, message) { service.syncModels(preview, selected) }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable internal fun ChannelTools(service: Management, row: JSONObject, user: Account, action: ActionState, values: MutableMap<String, String>) {
    val operate = user.can("channel", "operate")
    val sensitive = user.can("channel", "sensitive_write")
    if (user.can("channel", "write")) PriorityMove(service, row, action)
    ProviderTools(service, row, user, action)
    Disclosure(str(R.string.request_policy)) {
        Fetch(row, fetch = {
            service.call("api/channel/ops", params = mapOf("auto_ban" to flag(row.opt("auto_ban"), true).toString())).getJSONObject("data")
        }) { ops ->
            val policy = ops.optJSONObject("request_policy")
            PairLine(str(R.string.retries), ops.text("retry_times"))
            PairLine(str(R.string.channel_disable), str(if (policy?.optBoolean("automatic_disable") == true) R.string.enabled else R.string.disabled))
        }
    }
    if (!operate && !sensitive) return
    val name = row.title(CHANNELS)
    val resources = LocalResources.current
    val multi = row.optJSONObject("channel_info")?.optBoolean("is_multi_key") == true
    Disclosure(str(R.string.channel_tools)) {
        if (operate) {
            var model by remember { mutableStateOf(row.text("test_model")) }
            var stream by remember { mutableStateOf(false) }
            val test = str(R.string.test_channel)
            val hint = str(R.string.test_hint, name)
            FormInput(str(R.string.test_model), model, "probe_model") { model = it }
            ToggleLine(str(R.string.stream_test), stream) { stream = it }
            ToolButton(test) { action.ask(test, hint) {
                action.notice = resources.getString(R.string.elapsed_seconds, service.channelTest(row, model, stream).toString())
                action.remain = true
            } }
            if (!multi) {
                val balance = str(R.string.check_balance)
                val message = str(R.string.confirm_action, balance, name)
                ToolButton(balance) { action.ask(balance, message) {
                    action.notice = resources.getString(R.string.upstream_balance, service.channelBalance(row).toString())
                    action.remain = true
                } }
            }
            var show by remember { mutableStateOf(false) }
            ToolButton(str(R.string.load_models)) { show = !show }
            if (show) Fetch(row, fetch = { service.upstreamModels(row) }) { names ->
                if (names.isEmpty()) Empty(str(R.string.empty)) else {
                    Text(names.joinToString(", "), style = type.bodyMedium)
                    if (user.can("channel", "write")) ToolButton(str(R.string.merge_models)) {
                        values["models"] = (values["models"].orEmpty().split(',') + names).map(String::trim).filter(String::isNotEmpty).distinct().joinToString(",")
                        show = false
                    }
                }
            }
        }
        if (sensitive) {
            val copy = str(R.string.duplicate_channel)
            val question = str(R.string.confirm_action, copy, name)
            ToolButton(copy) { action.ask(copy, question) { service.copyChannel(row) } }
        }
    }
    if (user.root) {
        var request by remember { mutableStateOf<ChannelKeyRead?>(null) }
        val title = str(R.string.view_key)
        request?.let { VerifyOperation(service, action, it, title, name) { request = null } }
        Disclosure(str(R.string.key_access)) { ToolButton(title) { request = ChannelKeyRead(row.recordId()) } }
    }
    if (multi && operate) Disclosure(str(R.string.key_status)) {
        for ((command, res) in mapOf("enable_all_keys" to R.string.enable_keys, "disable_all_keys" to R.string.disable_keys,
            "delete_disabled_keys" to R.string.remove_keys)) {
            if (command == "delete_disabled_keys" && !sensitive) continue
            val title = str(res)
            val message = str(R.string.confirm_action, title, name)
            ToolButton(title, command != "enable_all_keys") {
                action.ask(title, message, command != "enable_all_keys") { service.changeKey(row, null, command) }
            }
        }
        var page by remember { mutableIntStateOf(1) }
        var revision by remember { mutableIntStateOf(0) }
        Fetch(page, revision, fetch = { service.channelKeys(row, page) }) { data ->
            if (data.items.isEmpty()) Empty(str(R.string.empty))
            for (item in data.items) {
                val index = item.optInt("index")
                val key = str(R.string.key_index, index + 1)
                val enabled = item.optInt("status") == 1
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(key, Modifier.weight(1f))
                    val label = str(if (enabled) R.string.disable else R.string.enable)
                    val message = str(R.string.confirm_action, label, "$name · $key")
                    TextButton({ action.ask(label, message, enabled) {
                        service.changeKey(row, index, if (enabled) "disable_key" else "enable_key")
                        action.remain = true; revision++
                    } }) { Text(label) }
                    if (sensitive) {
                        val remove = str(R.string.delete)
                        val question = str(R.string.confirm_removal, "$name · $key")
                        TextButton({ action.ask(remove, question, true) { service.changeKey(row, index, "delete_key") } }) { Text(remove, color = colors.error) }
                    }
                }
            }
            if (page > 1 || data.total > PAGE_SIZE) Row {
                TextButton({ page-- }, enabled = page > 1) { Text(str(R.string.previous)) }
                TextButton({ page++ }, enabled = data.total > page * PAGE_SIZE) { Text(str(R.string.next)) }
            }
        }
    }
}

@Composable internal fun AdminStats(service: Management, site: Site, revision: Int) {
    val days = remember(revision) { recentDays() }
    var mode by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    val dimensions = listOf("model_name", "username", "use_group")
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Choices(listOf(str(R.string.statistics_by_model), str(R.string.statistics_by_user), str(R.string.statistics_by_group)), mode) { mode = it; query = "" }
        Spacer(Modifier.height(12.dp))
        SearchField(str(R.string.search), query) { query = it }
        Fetch(revision, mode, fetch = {
            val params = mapOf("start_timestamp" to days.first().toString(), "end_timestamp" to (System.currentTimeMillis() / 1000).toString())
            val route = listOf("api/data/", "api/data/users", "api/data/flow")[mode]
            service.call(route, params = params).optJSONArray("data").objects()
        }) { data ->
            val stats = remember(data, query, mode) {
                data.groupBy { it.text(dimensions[mode]) }.filterKeys { it.contains(query, true) }
                    .map { (name, rows) -> Triple(name, rows.sumOf { it.optLong("count") }, rows.sumOf { it.optLong("quota") }) }
                    .sortedByDescending { it.second }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (mode == 0) item { Panel { UsageChart(site, days, data) } }
                if (stats.isEmpty()) item { Empty() }
                items(stats) { (name, requests, cost) ->
                    Panel { Column(Modifier.padding(16.dp)) {
                        Text(name.ifBlank { "—" }, style = type.titleMedium)
                        PairLine(str(R.string.request_total, number(requests)), site.amount(cost))
                    } }
                }
            }
        }
    }
}

@Composable private fun VendorSelection(service: Management, ids: Set<Long>, title: String, action: ActionState) {
    val merge = service.area == VENDORS
    var value by remember { mutableStateOf("") }
    var preview by remember(ids, value) { mutableStateOf(false) }
    val target = value.toLongOrNull() ?: -1
    FormInput(str(if (merge) R.string.target_vendor else R.string.vendor_id), value, "target_vendor", number = true) { value = it }
    ToolButton(str(R.string.assignment_preview), enabled = ids.size in 1..1000 && (if (merge) target > 0 && target !in ids else target >= 0)) { preview = true }
    if (preview) Fetch(ids, target, fetch = { service.vendorOperation(ids, target).also { it.optJSONArray("models").objects() } }) { data ->
        val vendor = data.optJSONObject("target")?.text("name") ?: "—"
        val names = data.optJSONArray("models").objects().map { it.text("model_name") }
        PairLine(str(R.string.vendor), vendor)
        Text(str(R.string.model_count, names.size))
        Text(names.take(50).joinToString(", ") + if (names.size > 50) "…" else "", style = type.bodySmall)
        val message = str(if (merge) R.string.merge_warning else R.string.confirm_change, vendor)
        ToolButton(title, merge, data.text("version").isNotBlank()) {
            action.ask(title, message, merge) { service.vendorOperation(ids, target, data.getString("version")) }
        }
    }
}

@Composable private fun PriorityMove(service: Management, row: JSONObject, action: ActionState) {
    val title = str(R.string.priority_move)
    Disclosure(title) {
        var value by remember { mutableStateOf("") }
        var position by remember { mutableStateOf("before") }
        var preview by remember(value, position) { mutableStateOf(false) }
        val target = value.toLongOrNull() ?: 0
        FormInput(str(R.string.target_channel), value, "target_channel", number = true) { value = it }
        Picker(str(R.string.move_position), position, mapOf("before" to str(R.string.higher_priority), "same" to str(R.string.same_priority),
            "after" to str(R.string.lower_priority))) { position = it }
        ToolButton(str(R.string.preview_changes), enabled = target > 0 && target != row.recordId()) { preview = true }
        if (preview) Fetch(value, position, fetch = { service.reorder(row.recordId(), target, position).also { it.optJSONArray("changes").objects() } }) { data ->
            val changes = data.optJSONArray("changes").objects()
            if (changes.isEmpty()) Text(str(R.string.no_changes)) else {
                for (item in changes) PairLine("#${item.text("id")}", "${item.text("previous")} → ${item.text("priority")}")
                val message = str(R.string.confirm_change, row.title(CHANNELS))
                ToolButton(title) { action.ask(title, message) { service.reorder(row.recordId(), target, position, data.getString("expected_revision")) } }
            }
        }
    }
}

@Composable internal fun PrefillPicker(service: Management, values: MutableMap<String, String>) {
    Disclosure(str(R.string.apply_prefill)) {
        Fetch(service, fetch = { service.prefills() }) { groups ->
            if (groups.isEmpty()) Empty(str(R.string.empty)) else {
                var choice by remember { mutableStateOf(groups.first()) }
                val options = groups.associate { it.text("id") to it.text("name") }
                Picker(str(R.string.prefills), choice.text("id"), options) { id -> choice = groups.first { it.text("id") == id } }
                val target = when (choice.text("type")) { "endpoint" -> "endpoints"; "tag" -> "tags"; else -> "models" }
                val endpoint = target == "endpoints"
                val items = if (endpoint) choice.text("items") else choice.prefillItems().joinToString(",")
                Text(items, style = type.bodyMedium)
                ToolButton(str(if (endpoint) R.string.prefill_endpoint else R.string.apply_prefill), enabled = items.isNotBlank()) {
                    values[target] = if (endpoint) items else (values[target].orEmpty() + "," + items).split(',')
                        .map(String::trim).filter(String::isNotBlank).distinct().joinToString(",")
                }
            }
        }
    }
}

@Composable internal fun ModelUsage(service: Management) {
    Disclosure(str(R.string.model_usage)) {
        Fetch(service, fetch = { service.call("api/models/square_usage", params = mapOf("days" to "7")).optJSONArray("data").objects() }) { rows ->
            var query by remember { mutableStateOf("") }
            var metric by remember { mutableStateOf("requests") }
            var limit by remember(query, metric) { mutableIntStateOf(PAGE_SIZE) }
            val labels = mapOf("requests" to str(R.string.requests), "tokens" to str(R.string.tokens))
            Picker(str(R.string.usage), metric, labels) { metric = it }
            SearchField(str(R.string.search_model), query) { query = it }
            val results = remember(rows, query, metric) {
                rows.filter { it.text("model_name").contains(query, true) }.sortedByDescending { it.optLong(metric) }
            }
            if (results.isEmpty()) Empty()
            for (row in results.take(limit)) PairLine(row.text("model_name"), number(row.optLong(metric)))
            if (results.size > limit) ToolButton(str(R.string.show_more)) { limit += PAGE_SIZE }
        }
    }
}
