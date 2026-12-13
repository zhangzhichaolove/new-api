package peak.chao.newapi.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import peak.chao.newapi.data.Area.*

@Composable internal fun SystemTools(service: Management, action: ActionState) {
    val context = LocalContext.current
    val resources = LocalResources.current
    when (service.area) {
        PLUGINS -> PluginStore(service, action)
        PROCESSING -> ProcessingPreview(service, action)
        USERS -> Disclosure(str(R.string.twofa_stats)) {
            Fetch(service, fetch = { service.call("api/user/2fa/stats").getJSONObject("data") }) { data ->
                PairLine(str(R.string.users), "${data.text("enabled_users")} / ${data.text("total_users")}")
                PairLine(str(R.string.enabled), data.text("enabled_rate"))
            }
        }
        PRICES -> Disclosure(str(R.string.pricing_issues)) {
            Fetch(service, fetch = { service.call("api/option/model_pricing/issues").optJSONArray("data").objects() }) { rows ->
                if (rows.isEmpty()) Empty()
                for (row in rows) PairLine(row.text("model_name"), "${row.text("plugin_name")} · ${row.text("reason")}")
            }
        }
        NODES -> Disclosure(str(R.string.performance)) {
            Fetch(service, fetch = { service.call("api/performance/stats").getJSONObject("data") }) { stats ->
                PairLine(str(R.string.memory_used), Formatter.formatFileSize(context, stats.optJSONObject("memory_stats")?.optLong("alloc") ?: 0))
                PairLine(str(R.string.cache_size), Formatter.formatFileSize(context, stats.optJSONObject("disk_cache_info")?.optLong("total_size") ?: 0))
            }
            for ((op, res) in mapOf("gc" to R.string.run_gc, "disk_cache" to R.string.clear_disk,
                "reset_stats" to R.string.reset_stats, "stale-instances" to R.string.clear_stale)) {
                val title = str(res)
                val message = str(R.string.confirm_action, title, str(R.string.system))
                ToolButton(title) { action.ask(title, message, op != "gc") { service.maintenance(op) } }
            }
        }
        JOBS -> Disclosure(str(R.string.admin_actions)) {
            var days by remember { mutableStateOf("90") }
            FormInput(str(R.string.keep_days), days, "keep_days", number = true) { days = it }
            val cleanup = str(R.string.cleanup_logs)
            val duration = days.toIntOrNull() ?: 0
            ToolButton(cleanup, true, duration in 1..3650) {
                val before = System.currentTimeMillis() / 1000 - duration * 86400L
                action.ask(cleanup, resources.getString(R.string.cleanup_before, dateTime(before, "yyyy-MM-dd HH:mm")), true) {
                    service.maintenance("log-cleanup", before)
                }
            }
            val title = str(R.string.clear_history)
            val message = str(R.string.confirm_removal, str(R.string.jobs))
            ToolButton(title, true) { action.ask(title, message, true) { service.maintenance("history") } }
        }
        else -> Unit
    }
}

@Composable internal fun PluginVersions(service: Management, row: JSONObject, action: ActionState) {
    Disclosure(str(R.string.plugin_versions)) {
        Fetch(row, fetch = { service.pluginVersions(row) }) { versions ->
            if (versions.isEmpty()) Empty()
            for (version in versions) {
                val name = version.text("version")
                PairLine(name, if (version.optBoolean("active")) str(R.string.active_version) else version.text("remark"))
                if (!version.optBoolean("active")) for (remove in listOf(false, true)) {
                    val title = str(if (remove) R.string.delete else R.string.activate_version)
                    val message = str(R.string.confirm_action, title, "${row.title(PLUGINS)} · $name")
                    ToolButton(title, remove) { action.ask(title, message, remove) { service.pluginVersion(row, version, remove) } }
                }
            }
        }
    }
}

@Composable internal fun ProcessingForm(service: Management, row: JSONObject?, action: ActionState) {
    var name by remember { mutableStateOf(row?.text("name").orEmpty()) }
    var plugin by remember { mutableStateOf(row?.text("plugin").orEmpty()) }
    var global by remember { mutableStateOf(row?.optBoolean("global") == true) }
    var enabled by remember { mutableStateOf(row?.optBoolean("enabled") == true) }
    var groups by remember { mutableStateOf(row?.optJSONArray("groups").strings().joinToString(",")) }
    var models by remember { mutableStateOf(row?.optJSONArray("models").strings().joinToString(",")) }
    var config by remember { mutableStateOf(if (row == null) "{}" else "") }
    val manual = row?.optJSONObject("plugin_scope") == null
    val save = str(R.string.save)
    val message = str(R.string.confirm_change, name)
    FormPanel {
        FormInput(str(R.string.name), name, "name") { name = it }
        if (row == null) Fetch(service, fetch = { service.pluginOptions().filter { it.optBoolean("transform") } }) { options ->
            if (options.isEmpty()) Empty() else Picker(str(R.string.plugin_key), plugin, options.associate { it.text("key") to it.text("name") }) { plugin = it }
        } else PairLine(str(R.string.plugin_key), plugin)
        ToggleLine(str(R.string.enabled), enabled) { enabled = it }
        if (manual) {
            ToggleLine(str(R.string.global_instance), global) { global = it }
            FormInput(str(R.string.group), groups, "groups") { groups = it }
            FormInput(str(R.string.model_csv), models, "models", multiline = true) { models = it }
        }
        val valid = (config.isBlank() && row != null) || (config.trimStart().startsWith('{') && validDocument(config))
        FormInput(str(if (row == null) R.string.instance_config else R.string.replace_config), config, "config", secret = true,
            multiline = true, invalid = !valid) { config = it }
        Primary(save, action.busy, valid && plugin.isNotBlank() && name.trim().length in 1..64) {
            val body = JSONObject().put("name", name.trim()).put("plugin", plugin.trim()).put("enabled", enabled)
            if (manual) body.put("global", global).put("groups", JSONArray(groups.split(',').map(String::trim).filter(String::isNotEmpty)))
                .put("models", JSONArray(models.split(',').map(String::trim).filter(String::isNotEmpty)))
            if (config.isNotBlank()) body.put("config", JSONObject(config))
            action.ask(save, message) { service.changeInstance(row, body) }
        }
    }
    if (row != null) FormPanel {
        for ((move, label) in mapOf(-1 to R.string.move_up, 1 to R.string.move_down, 0 to R.string.delete)) {
            val title = str(label)
            val question = str(R.string.confirm_action, title, row.title(PROCESSING))
            ToolButton(title, move == 0) { action.ask(title, question, move == 0) { service.changeInstance(row, null, move) } }
        }
    }
}

@Composable internal fun DeploymentTools(service: Management, row: JSONObject, action: ActionState) {
    DeploymentUpdate(service, row, action)
    Disclosure(str(R.string.containers)) {
        Fetch(row, fetch = {
            service.call("api/deployments/${safeSegment(row.text("id"))}/containers").getJSONObject("data").optJSONArray("containers").objects()
        }) { items ->
            if (items.isEmpty()) Empty()
            for (container in items) {
                val id = container.text("container_id")
                PairLine(id, "${container.text("hardware")} · ${container.text("status")}")
                var details by remember(id) { mutableStateOf(false) }
                ToolButton(str(R.string.container_detail)) { details = !details }
                if (details) Fetch(id, fetch = {
                    service.call("api/deployments/${safeSegment(row.text("id"))}/containers/${safeSegment(id)}").getJSONObject("data")
                }) { item ->
                    for (field in listOf("container_id", "image_url", "hardware", "status", "location", "traffic_port", "created_at")) {
                        if (item.text(field).isNotBlank()) PairLine(fieldLabel(field), item.text(field))
                    }
                }
                var show by remember(id) { mutableStateOf(false) }
                ToolButton(str(R.string.logs)) { show = !show }
                if (show) Fetch(id, fetch = {
                    service.call("api/deployments/${safeSegment(row.text("id"))}/logs", params = mapOf("container_id" to id, "limit" to "100")).text("data")
                }) { logs -> Text(logs.take(16000), style = type.bodySmall) }
            }
        }
    }
    Disclosure(str(R.string.extend_deployment)) {
        var hours by remember { mutableStateOf("") }
        val duration = hours.toIntOrNull() ?: 0
        FormInput(str(R.string.hours), hours, "duration_hours", number = true) { hours = it }
        val title = str(R.string.extend_deployment)
        val message = str(R.string.extend_hint, row.title(DEPLOYMENTS), duration)
        ToolButton(title, enabled = duration > 0) { action.ask(title, message) {
            service.call("api/deployments/${safeSegment(row.text("id"))}/extend", "POST", body = JSONObject().put("duration_hours", duration))
        } }
    }
}

@Composable internal fun CreateDeployment(service: Management, action: ActionState) {
    val inputs = remember { mutableStateMapOf("gpus_per_container" to "1", "replica_count" to "1", "duration_hours" to "1") }
    var estimate by remember { mutableStateOf<Map<String, String>?>(null) }
    val fields = mapOf("resource_private_name" to R.string.name, "image_url" to R.string.image_address,
        "gpus_per_container" to R.string.gpus, "replica_count" to R.string.replicas, "duration_hours" to R.string.hours, "traffic_port" to R.string.traffic_port)
    FormPanel {
        for ((key, label) in fields) {
            FormInput(str(label), inputs[key].orEmpty(), key, number = key !in listOf("resource_private_name", "image_url")) {
                inputs[key] = it; estimate = null
            }
        }
        for ((key, route, label) in listOf(Triple("hardware_id", "hardware-types", R.string.field_hardware), Triple("location", "locations", R.string.location))) {
            Fetch(key, fetch = {
                service.call("api/deployments/$route").getJSONObject("data").getJSONArray(route.replace('-', '_')).objects()
                    .associate { it.text("id") to it.text("name") }
            }) { choices -> Picker(str(label), inputs[key].orEmpty(), choices) { inputs[key] = it; estimate = null } }
        }
        val valid = listOf("gpus_per_container", "duration_hours", "replica_count", "hardware_id", "location").all { (inputs[it]?.toIntOrNull() ?: 0) > 0 } &&
            !inputs["resource_private_name"].isNullOrBlank() && !inputs["image_url"].isNullOrBlank() &&
            (inputs["traffic_port"].isNullOrBlank() || inputs["traffic_port"]?.toIntOrNull() in 1..65535)
        Primary(str(R.string.estimate), enabled = valid) { estimate = inputs.toMap() }
        estimate?.let { snapshot ->
            val name = snapshot.getValue("resource_private_name").trim()
            val base = JSONObject().put("hardware_id", snapshot.getValue("hardware_id").toInt())
                .put("duration_hours", snapshot.getValue("duration_hours").toInt()).put("gpus_per_container", snapshot.getValue("gpus_per_container").toInt())
                .put("location_ids", JSONArray().put(snapshot.getValue("location").toInt()))
            val replicas = snapshot.getValue("replica_count").toInt()
            Fetch(snapshot, fetch = {
                val available = service.call("api/deployments/check-name", params = mapOf("name" to name)).getJSONObject("data").getBoolean("available")
                if (!available) null else {
                    val quote = JSONObject(base.toString()).put("currency", "usdc").put("replica_count", replicas).put("duration_type", "hour")
                        .put("duration_qty", base.getInt("duration_hours")).put("hardware_qty", base.getInt("gpus_per_container"))
                    service.call("api/deployments/price-estimation", "POST", body = quote).getJSONObject("data")
                }
            }) { data ->
                if (data == null) Text(str(R.string.name_taken), color = colors.error) else {
                    val cost = "${data.text("estimated_cost")} ${data.text("currency")}".trim()
                    PairLine(str(R.string.estimate), cost)
                    val create = str(R.string.create)
                    val message = str(R.string.deploy_price, name, cost)
                    Primary(create, action.busy, data.optBoolean("estimation_valid") && data.optDouble("estimated_cost") >= 0) {
                        val container = JSONObject().put("replica_count", replicas)
                        snapshot["traffic_port"]?.toIntOrNull()?.let { container.put("traffic_port", it) }
                        val request = base.put("resource_private_name", name).put("container_config", container)
                            .put("registry_config", JSONObject().put("image_url", snapshot.getValue("image_url").trim()))
                        action.ask(create, message) { service.call(method = "POST", body = request) }
                    }
                }
            }
        }
    }
}

@Composable internal fun AffinityCache(service: Management, action: ActionState) {
    val resources = LocalResources.current
    Disclosure(str(R.string.affinity_cache)) {
        Fetch(service, action, fetch = { service.call("api/option/channel_affinity_cache").getJSONObject("data") }) { stats ->
            PairLine(str(R.string.cache_size), "${stats.text("total")} / ${stats.text("cache_capacity")}")
            val rules = stats.optJSONObject("by_rule_name") ?: JSONObject()
            val names = rules.keys().asSequence().filter(String::isNotBlank).toList()
            var rule by remember(stats) { mutableStateOf("") }
            Picker(str(R.string.rule_name), rule, mapOf("" to str(R.string.all)) + names.associateWith { "$it · ${rules.optInt(it)}" }) { rule = it }
            val title = str(R.string.cache_remove)
            val message = str(R.string.confirm_action, title, rule.ifEmpty { str(R.string.all) })
            ToolButton(title, danger = true, enabled = stats.optInt("total") > 0) {
                val query = if (rule.isEmpty()) mapOf("all" to "true") else mapOf("rule_name" to rule)
                action.ask(title, message, true) {
                    val count = service.call("api/option/channel_affinity_cache", "DELETE", query).getJSONObject("data").getInt("deleted")
                    action.notice = resources.getString(R.string.record_total, count)
                }
            }
        }
    }
}

@Composable internal fun ServerFiles(service: Management, action: ActionState) {
    val context = LocalContext.current
    val resources = LocalResources.current
    Disclosure(str(R.string.server_logs)) {
        Fetch(service, action, fetch = { service.call("api/performance/logs").getJSONObject("data") }) { data ->
            if (!data.optBoolean("enabled")) { Empty(str(R.string.disabled)); return@Fetch }
            PairLine(str(R.string.record_total, data.optInt("file_count")), Formatter.formatFileSize(context, data.optLong("total_size")))
            val files = data.optJSONArray("files").objects()
            var limit by remember { mutableIntStateOf(10) }
            for (file in files.take(limit)) PairLine(file.text("name"), Formatter.formatFileSize(context, file.optLong("size")))
            if (limit < files.size) ToolButton(str(R.string.show_more)) { limit += PAGE_SIZE }
            var mode by remember { mutableStateOf("by_days") }
            var keep by remember { mutableStateOf("30") }
            val labels = mapOf("by_days" to str(R.string.keep_days), "by_count" to str(R.string.keep_files))
            Picker(str(R.string.field_action), mode, labels) { mode = it }
            FormInput(labels.getValue(mode), keep, "keep_server_logs", number = true) { keep = it }
            val title = str(R.string.prune_files)
            val prompt = str(R.string.confirm_action, title, "${labels.getValue(mode)} · $keep")
            ToolButton(title, true, keep.toIntOrNull() in 1..36500 && files.isNotEmpty()) {
                action.ask(title, prompt, true) {
                    val reply = service.call("api/performance/logs", "DELETE", mapOf("mode" to mode, "value" to keep)).getJSONObject("data")
                    action.notice = resources.getString(R.string.record_total, reply.getInt("deleted_count"))
                }
            }
        }
    }
}

@Composable private fun DeploymentUpdate(service: Management, row: JSONObject, action: ActionState) {
    val title = str(R.string.update_deployment)
    Disclosure(title) {
        val values = remember(row) { mutableStateMapOf<String, String>() }
        val labels = mapOf("image_url" to R.string.image_address, "traffic_port" to R.string.traffic_port, "command" to R.string.startup_command,
            "entrypoint" to R.string.entry_point, "args" to R.string.startup_args, "env_variables" to R.string.variables,
            "secret_env_variables" to R.string.secret_variables, "registry_username" to R.string.registry_user, "registry_secret" to R.string.registry_secret)
        val draft = JSONObject()
        var valid = true
        for ((key, label) in labels) {
            val raw = values[key].orEmpty().trim()
            val multiline = key.endsWith("variables") || key in listOf("entrypoint", "args")
            val value = when {
                raw.isBlank() -> null
                key == "traffic_port" -> raw.toIntOrNull()?.takeIf { it in 1..65535 }
                !multiline -> raw
                !validDocument(raw) -> null
                key.endsWith("variables") && raw.startsWith('{') -> JSONObject(raw).takeIf { obj -> obj.keys().asSequence().all { obj.opt(it) is String } }
                !key.endsWith("variables") && raw.startsWith('[') -> JSONArray(raw).takeIf { arr -> (0 until arr.length()).all { arr.opt(it) is String } }
                else -> null
            }
            val invalid = raw.isNotBlank() && value == null
            if (invalid) valid = false else if (value != null) draft.put(key, value)
            FormInput(str(label), values[key].orEmpty(), "deploy_$key", secret = key.contains("secret"), multiline = multiline,
                invalid = invalid, number = key == "traffic_port") { values[key] = it }
        }
        val prompt = str(R.string.confirm_change, row.title(DEPLOYMENTS))
        Primary(title, action.busy, valid && draft.length() > 0) {
            action.ask(title, prompt, true) { service.call("api/deployments/${safeSegment(row.text("id"))}", "PUT", body = draft) }
        }
    }
}
