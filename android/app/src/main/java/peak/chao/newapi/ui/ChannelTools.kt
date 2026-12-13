package peak.chao.newapi.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource as str
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*

@Composable internal fun ChannelFleetTools(service: Management, user: Account, action: ActionState) {
    val operate = user.can("channel", "operate")
    val write = user.can("channel", "write")
    val sensitive = user.can("channel", "sensitive_write")
    val resources = LocalResources.current
    Disclosure(str(R.string.fleet_tools)) {
        var balanceId by remember { mutableStateOf("") }
        val commands = buildMap {
            if (operate) {
                put("test", R.string.test_all_channels)
                put("update_balance", R.string.refresh_balances)
                put("detect_all", R.string.detect_changes)
            }
            if (write) put("apply_all", R.string.apply_all_changes)
            if (sensitive) put("disabled", R.string.remove_disabled)
        }
        for ((command, label) in commands) {
            val title = str(label)
            val danger = command in listOf("disabled", "apply_all")
            val warning = if (command == "disabled") str(R.string.fleet_remove_warning) else str(R.string.fleet_warning, title)
            ToolButton(title, danger) {
                action.ask(title, warning, danger) {
                    val result = service.channelFleet(command)
                    action.notice = when (command) {
                        "disabled" -> resources.getString(R.string.record_total, result.getInt("count"))
                        "apply_all" -> resources.getString(R.string.changes_summary, result.getInt("processed_channels"),
                            result.getInt("added_models"), result.getInt("removed_models"), result.optJSONArray("failed_channel_ids").strings().joinToString().ifEmpty { "—" })
                        else -> {
                            if (command == "update_balance") balanceId = result.getString("task_id")
                            action.remain = true
                            "${result.text("status")} · ${result.getString("task_id")}"
                        }
                    }
                }
            }
        }
        if (balanceId.isNotBlank()) {
            var revision by remember { mutableIntStateOf(0) }
            ToolButton(str(R.string.balance_progress)) { revision++ }
            Fetch(balanceId, revision, fetch = {
                service.call("api/channel/update_balance/task/${safeSegment(balanceId)}", channelAction = "operate").getJSONObject("data")
            }) { data ->
                PairLine(str(R.string.status), data.text("status"))
                if (data.text("state").isNotBlank()) PairLine(str(R.string.field_progress), data.text("state"))
            }
        }
    }
    if (!operate && !write) return
    Disclosure(str(R.string.tag_tools)) {
        var tag by remember { mutableStateOf("") }
        val fields = remember { mutableStateMapOf<String, String>() }
        FormInput(str(R.string.tags), tag, "channel_tag") { tag = it }
        if (operate) for ((command, label) in mapOf("enabled" to R.string.enable, "disabled" to R.string.disable)) {
            val title = str(label)
            val message = str(R.string.confirm_action, title, "${str(R.string.tags)} · $tag")
            ToolButton(title, command == "disabled", tag.isNotBlank()) {
                action.ask(title, message, command == "disabled") { service.changeTag(tag, command) }
            }
        }
        if (write) {
            val options = buildMap {
                put("new_tag", R.string.rename_tag); put("priority", R.string.priority); put("weight", R.string.weight)
                put("models", R.string.model_csv); put("groups", R.string.group); put("model_mapping", R.string.model_mapping)
                if (sensitive) { put("param_override", R.string.param_override); put("header_override", R.string.header_override) }
            }
            var valid = tag.isNotBlank() && fields.values.any(String::isNotBlank)
            for ((key, label) in options) {
                val value = fields[key].orEmpty()
                val incorrect = value.isNotBlank() && when (key) {
                    "weight" -> (value.toLongOrNull() ?: -1) < 0
                    "priority" -> value.toLongOrNull() == null
                    "model_mapping", "header_override", "param_override" -> !validDocument(value)
                    else -> false
                }
                if (incorrect) valid = false
                FormInput(str(label), value, "tag_$key", secret = key == "header_override", invalid = incorrect) { fields[key] = it }
            }
            val title = str(R.string.edit_tag)
            val message = str(R.string.confirm_action, title, tag)
            ToolButton(title, enabled = valid) {
                val changes = fields.toMap()
                action.ask(title, message) { service.changeTag(tag, "edit", changes) }
            }
        }
    }
}

@Composable internal fun ProviderTools(service: Management, row: JSONObject, user: Account, action: ActionState) {
    val name = row.title(Area.CHANNELS)
    val operate = user.can("channel", "operate")
    val sensitive = user.can("channel", "sensitive_write")
    if (operate) Disclosure(str(R.string.upstream_tools)) {
        var changes by remember { mutableStateOf<JSONObject?>(null) }
        val check = str(R.string.detect_changes)
        val hint = str(R.string.upstream_change_hint, name)
        ToolButton(check) { action.ask(check, hint) { changes = service.detectModels(row); action.remain = true } }
        changes?.let { preview ->
            val add = preview.optJSONArray("add_models").strings()
            val remove = preview.optJSONArray("remove_models").strings()
            val selected = remember(preview) { mutableStateMapOf<String, Boolean>() }
            if (add.isEmpty() && remove.isEmpty()) Empty(str(R.string.sync_empty))
            val write = user.can("channel", "write")
            for ((sign, models) in listOf("+" to add, "−" to remove)) for (model in models) {
                val key = "$sign $model"
                if (write) ToggleLine(key, selected[key] == true) { selected[key] = it } else Text(key)
            }
            if (write) {
                val additions = add.filter { selected["+ $it"] == true }.toSet()
                val removals = remove.filter { selected["− $it"] == true }.toSet()
                val count = additions.size + removals.size
                for (ignore in listOf(false, true)) {
                    val title = str(if (ignore) R.string.ignore_changes else R.string.apply_changes)
                    val message = str(R.string.confirm_action, title, name) + "\n" + str(R.string.selected_count, count)
                    ToolButton(title, removals.isNotEmpty(), count > 0 && (!ignore || removals.isEmpty())) {
                        action.ask(title, message, removals.isNotEmpty()) { service.applyModels(row, preview, additions, removals, ignore) }
                    }
                }
            }
        }
    }
    val provider = row.optInt("type")
    val commands = buildMap {
        when (provider) {
            4 -> if (sensitive) { put("version", R.string.field_version); put("pull", R.string.ollama_pull); put("delete", R.string.ollama_delete) }
            57 -> if (row.optJSONObject("channel_info")?.optBoolean("is_multi_key") != true) {
                put("usage", R.string.codex_usage); put("usage/reset-credits", R.string.codex_credits)
                if (sensitive) put("refresh", R.string.codex_refresh)
                if (operate) put("usage/reset", R.string.codex_reset)
            }
            62, 63 -> put("status", R.string.status)
        }
    }
    if (commands.isEmpty()) return
    Disclosure(str(R.string.provider_tools)) {
        var model by remember { mutableStateOf("") }
        if (provider == 4) FormInput(str(R.string.model), model, "ollama_model") { model = it }
        for ((command, label) in commands) {
            val title = str(label)
            val danger = command in listOf("delete", "usage/reset")
            val needsModel = command in listOf("pull", "delete")
            val message = str(R.string.confirm_action, title, if (needsModel) "$name · $model" else name)
            ToolButton(title, danger, !needsModel || model.isNotBlank()) {
                action.ask(title, message, danger) {
                    val details = service.providerAction(row, command, model)
                    if (details.length() != 0) {
                        action.notice = details.toString(2).take(8000)
                        action.remain = true
                    }
                }
            }
        }
    }
}

@Composable internal fun ChannelConfiguration(service: Management, user: Account, row: JSONObject?, values: MutableMap<String, String>, action: ActionState) {
    val type = values["type"].orEmpty()
    val setting = values.channelJson("setting")
    val other = values.channelJson("settings")
    if (setting == null || other == null) {
        Text(str(R.string.review_fields), color = colors.error)
        return
    }
    val canBind = user.can("task_plugin", "bind")
    if (canBind && type == "61") {
        Fetch(service, fetch = { service.pluginOptions() }) { options ->
            val available = options.filter { it.optBoolean("task") || it.optBoolean("provider") }
            if (available.isEmpty()) Empty()
            else Picker(str(R.string.plugin_key), setting.text("task_plugin_key"), available.associate { it.text("key") to it.text("name") }) { key ->
                values.changeProvider(type, available.first { it.text("key") == key })
            }
        }
    }
    Disclosure(str(R.string.channel_assistant)) {
        if (row == null) {
            val title = str(R.string.load_models)
            val hint = str(R.string.load_draft_models, values["base_url"].orEmpty().ifBlank { channelTypes[type].orEmpty() })
            ToolButton(title, enabled = !values["key"].isNullOrBlank() && (type != "61" || setting.text("task_plugin_key").isNotEmpty())) {
                val draft = values.toMap()
                action.ask(title, hint) {
                    val models = service.draftModels(draft)
                    if (models.isEmpty()) throw ApiError(Problem.RESPONSE)
                    values["models"] = (draft["models"].orEmpty().split(',') + models).map(String::trim).filter(String::isNotBlank).distinct().joinToString(",")
                    action.remain = true
                }
            }
        }
        for ((key, label) in mapOf("force_format" to R.string.force_format, "thinking_to_content" to R.string.thinking_content,
            "pass_through_body_enabled" to R.string.passthrough, "system_prompt_override" to R.string.prompt_override)) {
            ToggleLine(str(label), setting.optBoolean(key)) { values["setting"] = setting.put(key, it).toString() }
        }
        FormInput(str(R.string.system_prompt), setting.text("system_prompt"), "system_prompt", multiline = true) {
            values["setting"] = setting.put("system_prompt", it).toString()
        }
        val check = "upstream_model_update_check_enabled"
        val sync = "upstream_model_update_auto_sync_enabled"
        ToggleLine(str(R.string.check_updates), other.optBoolean(check)) {
            if (!it) other.put(sync, false)
            values["settings"] = other.put(check, it).toString()
        }
        if (other.optBoolean(check)) ToggleLine(str(R.string.auto_models), other.optBoolean(sync)) {
            values["settings"] = other.put(sync, it).toString()
        }
        if (canBind) {
            if (type == "60") Fetch(service, fetch = { service.pluginOptions() }) { options ->
                val extensions = options.filter { "new_api" in it.optJSONArray("upstreams").strings() }
                if (extensions.isNotEmpty()) {
                    Text(str(R.string.bind_permission), style = peak.chao.newapi.ui.type.titleMedium)
                    val bindings = setting.optJSONArray("task_extend_plugin_keys").strings()
                    for (item in extensions) {
                        val key = item.text("key")
                        ToggleLine(item.text("name"), key in bindings) { enable ->
                            val next = if (enable) bindings + key else bindings - key
                            values["setting"] = setting.put("task_extend_plugin_keys", org.json.JSONArray(next)).toString()
                            val models = values["models"].orEmpty().split(',').map(String::trim).filter(String::isNotBlank)
                            val declared = item.optJSONArray("models").strings()
                            val kept = extensions.filter { it.text("key") in next }.flatMap { it.optJSONArray("models").strings() }.toSet()
                            values["models"] = (if (enable) models + declared else models - (declared.toSet() - kept)).distinct().joinToString(",")
                        }
                    }
                }
            }
            Fetch(service, fetch = { service.channelInstances() }) { instances ->
                val selected = setting.optJSONArray("request_plugins").strings()
                if (instances.isNotEmpty() || selected.isNotEmpty()) Text(str(R.string.processing))
                for (id in (selected + instances.keys).distinct()) {
                    ToggleLine(instances[id] ?: id, id in selected) { enabled ->
                        val next = if (enabled) selected + id else selected - id
                        values["setting"] = setting.put("request_plugins", org.json.JSONArray(next)).toString()
                    }
                }
            }
        }
    }
}
