package peak.chao.newapi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import org.json.JSONArray
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import peak.chao.newapi.data.Area.*

private enum class Kind { TEXT, SECRET, MULTILINE, INTEGER, PRICE, JSON, CHOICE, FLAG }
private class Field(val key: String, val label: Int, val kind: Kind = Kind.TEXT, val default: String = "",
                    val required: Boolean = false, val choices: Map<String, String> = emptyMap(), val locked: Boolean = false) {
    fun valid(value: String): Boolean {
        if (value.isBlank()) return !required
        return when (kind) {
            Kind.INTEGER -> {
                val n = value.toLongOrNull() ?: return false
                when (key) {
                    "count" -> n in 1..100
                    "priority", "sort_order" -> true
                    "duration_value", "quota" -> n in 1..9007199254740991L
                    else -> n in 0..9007199254740991L
                }
            }
            Kind.PRICE -> value.toDoubleOrNull()?.let { it.isFinite() && it in 0.0..9999.0 } == true
            Kind.JSON -> validDocument(value)
            Kind.CHOICE -> value in choices || value.toIntOrNull() != null
            Kind.FLAG -> value in setOf("0", "1", "false", "true")
            Kind.SECRET -> key != "password" || value.length in 8..128
            else -> key !in listOf("username", "display_name") || value.trim().length <= 20
        }
    }
}

internal fun validDocument(value: String) = runCatching {
    val tokener = org.json.JSONTokener(value)
    val doc = tokener.nextValue()
    (doc is JSONObject || doc is JSONArray) && tokener.nextClean() == '\u0000'
}.getOrDefault(false)

internal val channelTypes = mapOf(
    "1" to "OpenAI", "60" to "New API", "14" to "Anthropic", "24" to "Gemini", "43" to "DeepSeek", "3" to "Azure",
    "4" to "Ollama", "20" to "OpenRouter", "17" to "Ali", "25" to "Moonshot", "40" to "SiliconFlow", "45" to "VolcEngine",
    "48" to "xAI", "8" to "Custom", "62" to "vLLM", "63" to "SGLang", "27" to "Perplexity", "42" to "Mistral", "38" to "Jina",
    "2" to "Midjourney", "5" to "MidjourneyPlus", "6" to "OpenAIMax", "7" to "OhMyGPT", "9" to "AILS",
    "10" to "AIProxy", "11" to "PaLM", "12" to "API2GPT", "13" to "AIGC2D", "15" to "Baidu",
    "16" to "Zhipu", "18" to "Xunfei", "19" to "360", "21" to "AIProxyLibrary", "22" to "FastGPT",
    "23" to "Tencent", "26" to "Zhipu_v4", "31" to "LingYiWanWu", "33" to "Aws", "34" to "Cohere",
    "35" to "MiniMax", "36" to "SunoAPI", "37" to "Dify", "39" to "Cloudflare", "41" to "VertexAi",
    "44" to "MokaAI", "46" to "BaiduV2", "47" to "Xinference", "49" to "Coze", "50" to "Kling",
    "51" to "Jimeng", "52" to "Vidu", "53" to "Submodel", "54" to "DoubaoVideo", "55" to "Sora",
    "56" to "Replicate", "57" to "Codex", "58" to "AdvancedCustom", "59" to "Sub2API", "61" to "TaskPlugin",
)

@Composable private fun fields(area: Area, user: Account, row: JSONObject?): List<Field> {
    val new = row == null
    val sensitive = user.can("channel", "sensitive_write")
    val canBind = user.can("task_plugin", "bind")
    return when (area) {
        CHANNELS -> buildList {
            add(Field("name", R.string.name, required = true))
            add(Field("type", R.string.channel_type, Kind.CHOICE, "1", choices = if (canBind) channelTypes else channelTypes - "61",
                locked = !sensitive || (!canBind && row?.optInt("type") == 61)))
            add(Field("base_url", R.string.upstream, locked = !sensitive))
            if (sensitive)
                add(Field("key", if (new) R.string.credential else R.string.replace_credential, Kind.SECRET, required = new))
            add(Field("models", R.string.model_csv, Kind.MULTILINE, required = true))
            add(Field("group", R.string.group, default = "default", required = true))
            add(Field("priority", R.string.priority, Kind.INTEGER, "0", true))
            add(Field("weight", R.string.weight, Kind.INTEGER, "0", true))
            add(Field("tag", R.string.tags))
            add(Field("test_model", R.string.test_model))
            add(Field("model_mapping", R.string.model_mapping, Kind.JSON))
            add(Field("status_code_mapping", R.string.status_mapping, Kind.JSON))
            add(Field("auto_ban", R.string.auto_ban, Kind.FLAG, "1"))
            add(Field("remark", R.string.remark, Kind.MULTILINE))
            if (sensitive) {
                add(Field("openai_organization", R.string.org_name))
                add(Field("param_override", R.string.param_override, Kind.JSON))
                add(Field("header_override", R.string.header_override, Kind.JSON))
                add(Field("setting", R.string.channel_config, Kind.JSON))
                add(Field("settings", R.string.other_settings, Kind.JSON))
            }
        }
        USERS -> buildList {
            add(Field("username", R.string.username, required = true))
            add(Field("display_name", R.string.display_name))
            if (new) add(Field("password", R.string.initial_password, Kind.SECRET, required = true))
            else {
                add(Field("group", R.string.group, default = "default", required = true))
                add(Field("remark", R.string.remark, Kind.MULTILINE))
                add(Field("password", R.string.new_password, Kind.SECRET))
            }
        }
        MODELS, VENDORS -> buildList {
            add(if (area == MODELS) Field("model_name", R.string.model, required = true) else Field("name", R.string.name, required = true))
            add(Field("description", R.string.description, Kind.MULTILINE))
            add(Field("icon", R.string.icon_name))
            if (area == MODELS) {
                add(Field("vendor_id", R.string.vendor_id, Kind.INTEGER, "0", true))
                add(Field("tags", R.string.tags))
                add(Field("name_rule", R.string.name_rule, Kind.CHOICE, "0", choices = mapOf("0" to str(R.string.exact),
                    "1" to str(R.string.prefix), "2" to str(R.string.contains_text), "3" to str(R.string.suffix))))
                add(Field("endpoints", R.string.endpoints, Kind.JSON))
                add(Field("sync_official", R.string.sync_official, Kind.FLAG, "1"))
            }
        }
        PREFILLS -> listOf(
            Field("name", R.string.name, required = true),
            Field("type", R.string.field_type, Kind.CHOICE, "model", choices = mapOf("model" to str(R.string.model),
                "tag" to str(R.string.tags), "endpoint" to str(R.string.endpoints))),
            Field("items", R.string.prefill_items, Kind.MULTILINE, required = true),
            Field("description", R.string.description, Kind.MULTILINE),
        )
        CODES -> buildList {
            add(Field("name", R.string.name, required = true))
            add(Field("quota", R.string.quota_units, Kind.INTEGER, required = true))
            if (new) add(Field("count", R.string.code_count, Kind.INTEGER, "1", true))
            add(Field("expired_time", R.string.expiry_epoch, Kind.INTEGER, "0", true))
        }
        MONITORS -> if (new) listOf(Field("model_name", R.string.model, required = true)) else emptyList()
        PLANS -> listOf(
            Field("title", R.string.name, required = true), Field("subtitle", R.string.description),
            Field("price_amount", R.string.price_usd, Kind.PRICE, required = true),
            Field("total_amount", R.string.quota_units, Kind.INTEGER, "0", true),
            Field("duration_unit", R.string.period, Kind.CHOICE, "month", choices = mapOf("hour" to str(R.string.hour_unit),
                "day" to str(R.string.day_unit), "month" to str(R.string.month_unit), "year" to str(R.string.year_unit), "custom" to str(R.string.custom_period))),
            Field("duration_value", R.string.period_value, Kind.INTEGER, "1", true),
            Field("custom_seconds", R.string.custom_seconds, Kind.INTEGER, "0", true),
            Field("max_purchase_per_user", R.string.purchase_limit, Kind.INTEGER, "0", true),
            Field("upgrade_group", R.string.upgrade_group), Field("downgrade_group", R.string.downgrade_group),
            Field("quota_reset_period", R.string.reset_period, Kind.CHOICE, "never", choices = mapOf("never" to str(R.string.never),
                "daily" to str(R.string.daily), "weekly" to str(R.string.weekly), "monthly" to str(R.string.monthly), "custom" to str(R.string.custom_period))),
            Field("quota_reset_custom_seconds", R.string.reset_seconds, Kind.INTEGER, "0", true),
            Field("sort_order", R.string.plan_sort, Kind.INTEGER, "0", true),
            Field("stripe_price_id", R.string.plan_stripe),
            Field("creem_product_id", R.string.plan_creem),
            Field("waffo_pancake_product_id", R.string.plan_pancake),
            Field("allow_balance_pay", R.string.balance_pay, Kind.FLAG, "true"),
            Field("allow_wallet_overflow", R.string.overflow_pay, Kind.FLAG, "true"),
        )
        else -> emptyList()
    }
}

@Composable internal fun FormPanel(content: @Composable ColumnScope.() -> Unit) {
    Panel { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content) }
}

@Composable internal fun FormInput(label: String, value: String, tag: String, secret: Boolean = false, multiline: Boolean = false,
                                  number: Boolean = false, invalid: Boolean = false, enabled: Boolean = true, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth().testTag(tag), enabled = enabled, label = { Text(label) }, shape = fieldShape,
        singleLine = !multiline, minLines = if (multiline) 3 else 1, maxLines = if (multiline) 9 else 1,
        isError = invalid, supportingText = if (invalid) ({ Text(str(R.string.invalid_field)) }) else null,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = when { secret -> KeyboardType.Password; number -> KeyboardType.Decimal; else -> KeyboardType.Text }))
}

@Composable internal fun ToggleLine(title: String, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = type.bodyLarge)
        Switch(checked = enabled, onCheckedChange = null)
    }
}

@Composable internal fun RecordForm(service: Management, user: Account, row: JSONObject?, action: ActionState, canPrefill: Boolean, model: String) {
    val area = service.area
    val editableUser = area != USERS || row == null || (row.optLong("id") != user.id && row.optInt("role") < user.role)
    val editable = editableUser && (area != CHANNELS || row == null || user.can("channel", "write")) &&
        !(area == CODES && row?.optInt("status") == 3)
    val specs = if (editable) fields(area, user, row) else emptyList()
    val values = remember(row, editable) {
        mutableStateMapOf<String, String>().apply {
            for (f in specs) put(f.key, when {
                area == MODELS && row == null && f.key == "model_name" -> model
                f.kind == Kind.SECRET || row == null || row.isNull(f.key) -> f.default
                area == PREFILLS && f.key == "items" && row.text("type") != "endpoint" -> row.prefillItems().joinToString("\n")
                else -> row.text(f.key)
            })
        }
    }
    val save = str(if (row == null) R.string.create else R.string.save)
    val title = row?.title(area).orEmpty()
    var channelMode by remember { mutableStateOf("single") }
    val multiKey = area == CHANNELS && row?.optJSONObject("channel_info")?.optBoolean("is_multi_key") == true
    var keyMode by remember { mutableStateOf("append") }
    var createAdmin by remember { mutableStateOf(false) }
    var verify by remember { mutableStateOf<UserOperation?>(null) }
    var advanced by remember { mutableStateOf(false) }
    if (area == CHANNELS && row != null) ChannelTools(service, row, user, action, values)
    if (area == PLUGINS && row == null) PluginImport(service, action)
    if (area == PROCESSING) ProcessingForm(service, row, action)
    if (area == DEPLOYMENTS && row == null) CreateDeployment(service, action)
    if (specs.isNotEmpty()) {
        if (area == MODELS && row == null) Disclosure(str(R.string.missing_models)) {
            Fetch(fetch = { service.missingModels() }) { models ->
                if (models.isEmpty()) Empty(str(R.string.empty))
                else Picker(str(R.string.model), values["model_name"].orEmpty(), models.associateWith { it }) { values["model_name"] = it }
            }
        }
        if (canPrefill && area in listOf(MODELS, CHANNELS)) PrefillPicker(service, values)
        FormPanel {
            if (area == USERS && user.root && row == null) ToggleLine(str(R.string.create_admin), createAdmin) { createAdmin = it }
            if (area == CHANNELS && row == null) Picker(str(R.string.key_mode), channelMode, mapOf("single" to str(R.string.key_single),
                "batch" to str(R.string.key_batch), "random" to str(R.string.key_random), "polling" to str(R.string.key_polling))) { channelMode = it }
            if (area == MONITORS) {
                Fetch(fetch = { service.availableModels() }) { models ->
                    if (models.isNotEmpty()) Picker(str(R.string.available), values["model_name"].orEmpty(), models.associateWith { it }) { values["model_name"] = it }
                }
            }
            specs.forEach { f ->
                val value = values[f.key].orEmpty()
                if (area == CHANNELS && f.key == "priority") ToggleLine(str(R.string.more_fields), advanced) { advanced = it }
                if (area == CHANNELS && !advanced && f.key !in listOf("name", "type", "base_url", "key", "models", "group")) return@forEach
                if (area == CHANNELS && f.key == "base_url" && user.can("channel", "sensitive_write")) {
                    ChannelConfiguration(service, user, row, values, action)
                }
                if (multiKey && f.key == "key") Picker(str(R.string.key_change), keyMode, mapOf(
                    "append" to str(R.string.append_keys), "replace" to str(R.string.replace_keys))) { keyMode = it }
                val multi = f.key == "key" && (channelMode != "single" || multiKey)
                val label = str(when {
                    multi -> R.string.keys_by_line
                    area == PREFILLS && f.key == "items" && values["type"] == "endpoint" -> R.string.endpoints
                    else -> f.label
                }) + if (f.required) " *" else ""
                when {
                    f.locked -> PairLine(label, f.choices[value] ?: value)
                    f.kind == Kind.CHOICE -> Picker(label, value, f.choices) {
                        if (area == CHANNELS && f.key == "type" && value != it) values.changeProvider(it)
                        else values[f.key] = it
                    }
                    f.kind == Kind.FLAG -> ToggleLine(label, value == "1" || value == "true") {
                        values[f.key] = if (area == PLANS) it.toString() else if (it) "1" else "0"
                    }
                    else -> FormInput(label, value, f.key, f.kind == Kind.SECRET || f.key == "header_override", multi || f.kind == Kind.MULTILINE || f.kind == Kind.JSON,
                        f.kind == Kind.PRICE || (f.kind == Kind.INTEGER && f.key != "priority"), value.isNotEmpty() && !f.valid(value)) { values[f.key] = it }
                }
            }
            val valid = specs.all { it.valid(values[it.key].orEmpty()) } &&
                (area != CHANNELS || values["type"] != "61" || !user.can("task_plugin", "bind") ||
                    !user.can("channel", "sensitive_write") || values.channelJson("setting")?.text("task_plugin_key").orEmpty().isNotBlank()) &&
                (area != PREFILLS || values["type"] != "endpoint" || validDocument(values["items"].orEmpty())) &&
                (values["duration_unit"] != "custom" || (values["custom_seconds"]?.toLongOrNull() ?: 0) > 0) &&
                (values["quota_reset_period"] != "custom" || (values["quota_reset_custom_seconds"]?.toLongOrNull() ?: 0) > 0)
            if (!advanced && area == CHANNELS && specs.dropWhile { it.key != "priority" }.any { !it.valid(values[it.key].orEmpty()) }) {
                Text(str(R.string.review_fields), style = type.bodySmall, color = colors.error)
            }
            val target = title.ifBlank { values[specs.first().key].orEmpty() }
            val replace = multiKey && keyMode == "replace" && values["key"].orEmpty().isNotBlank()
            val message = str(if (replace) R.string.replace_keys_warning else R.string.confirm_change, target)
            Primary(save, action.busy, valid) {
                val body = JSONObject()
                for (f in specs) {
                    val v = values[f.key].orEmpty()
                    if (row != null && area == CHANNELS && f.key !in listOf("name", "type", "group", "models") &&
                        (f.locked || v == row.text(f.key) || (row.isNull(f.key) && v == f.default))) continue
                    body.put(f.key, when (f.kind) {
                        Kind.CHOICE -> if (area == PLANS || area == PREFILLS) v else v.toIntOrNull() ?: return@Primary
                        Kind.FLAG -> if (area == PLANS) v == "true" || v == "1" else if (v == "1" || v == "true") 1 else 0
                        Kind.INTEGER -> v.toLongOrNull() ?: return@Primary
                        Kind.PRICE -> v.toDoubleOrNull() ?: return@Primary
                        Kind.SECRET -> v
                        else -> v.trim()
                    })
                }
                if (multiKey && body.text("key").isNotBlank()) body.put("key_mode", keyMode)
                when {
                    area == USERS && createAdmin -> verify = UserOperation(0, "create", body)
                    area == USERS && row != null && body.text("password").isNotEmpty() -> verify = UserOperation(row.recordId(), "update", body)
                    else -> action.ask(save, message, replace) { action.result = service.save(row, body, channelMode) }
                }
            }
        }
    }
    verify?.let { op -> VerifyOperation(service, action, op, save, values["username"].orEmpty()) { verify = null } }
    if (row == null) return
    if (area == PLUGINS) {
        PluginVersions(service, row, action)
        PluginPreview(service, row, action)
    }
    if (area == DEPLOYMENTS) DeploymentTools(service, row, action)
    if (area == USERS && editableUser) UserActions(service, row, user, action)
    if (area == PLANS) {
        Disclosure(str(R.string.reset_all_plan)) { ResetPlan(service, action, row.recordId(), null, title) }
        var id by remember { mutableStateOf("") }
        val label = str(R.string.bind_plan)
        val message = str(R.string.confirm_change, "$title → ID $id")
        FormPanel {
            FormInput(str(R.string.user_id), id, "user_id", number = true) { id = it }
            Primary(label, false, !action.busy && (id.toLongOrNull() ?: 0L) > 0) { action.ask(label, message) { service.bind(row, id.toLong()) } }
        }
    }
    if (area == DEPLOYMENTS) {
        var name by remember { mutableStateOf(title) }
        val message = str(R.string.confirm_change, "$title → $name")
        FormPanel {
            FormInput(str(R.string.name), name, "name") { name = it }
            Primary(save, false, !action.busy && name.isNotBlank() && name != title) { action.ask(save, message) { service.renameDeployment(row, name) } }
        }
    }
    if (area == ORDERS && row.text("status") == "pending") {
        val label = str(R.string.complete_order)
        val message = str(R.string.confirm_order, title, row.text("money"))
        Primary(label, action.busy) { action.ask(label, message, true) { service.complete(row) } }
    }
    val toggle = when (area) {
        CHANNELS -> user.can("channel", "operate")
        MODELS, PLANS, MONITORS, PLUGINS -> true
        CODES -> row.optInt("status") != 3
        else -> false
    }
    val remove = area in listOf(MODELS, VENDORS, PREFILLS, MONITORS, CODES, DEPLOYMENTS) || (area == NODES && row.text("status") == "stale") || (area == CHANNELS && user.can("channel", "sensitive_write"))
    if (toggle || remove) FormPanel {
        if (toggle) {
            val label = str(if (row.enabled(area)) R.string.disable else R.string.enable)
            val message = str(R.string.confirm_action, label, title)
            OutlinedButton(onClick = { action.ask(label, message, row.enabled(area)) { service.toggle(row) } }, enabled = !action.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
        }
        if (remove) {
            val label = str(R.string.delete)
            val message = str(R.string.confirm_removal, title)
            TextButton(onClick = { action.ask(label, message, true) { service.delete(row) } }, enabled = !action.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label, color = colors.error) }
        }
    }
}

@Composable private fun UserActions(service: Management, row: JSONObject, user: Account, action: ActionState) {
    val name = row.text("username")
    var amount by remember { mutableStateOf("") }
    var mode by remember { mutableIntStateOf(0) }
    val modes = listOf(str(R.string.credit), str(R.string.debit), str(R.string.overwrite))
    val value = amount.toLongOrNull()
    val message = str(R.string.confirm_quota, name, modes[mode], amount)
    val label = str(R.string.adjust_quota)
    FormPanel {
        Text(label, style = type.titleMedium)
        Choices(modes, mode) { mode = it }
        FormInput(str(R.string.quota_units), amount, "quota", number = true) { amount = it }
        Primary(label, false, !action.busy && value != null && value in 0..9007199254740991L && (value > 0 || mode == 2)) {
            val change = listOf("add", "subtract", "override")[mode]
            action.ask(label, message, mode != 0) { service.adjustQuota(row, change, requireNotNull(value)) }
        }
    }
    var operation by remember { mutableStateOf<UserOperation?>(null) }
    var operationTitle by remember { mutableStateOf("") }
    if (user.root && row.optInt("role") == 10) PermissionEditor(service, row) { op, title ->
        operationTitle = title; operation = op
    }
    UserSubscriptions(service, row, action)
    Disclosure(str(R.string.bindings)) {
        val builtIns = listOf("email", "github", "discord", "oidc", "wechat", "telegram", "linuxdo")
        for (binding in builtIns) {
            val key = when (binding) { "email" -> "email"; "linuxdo" -> "linux_do_id"; else -> "${binding}_id" }
            if (row.text(key).isBlank()) continue
            val labelText = str(R.string.unlink, if (binding == "email") str(R.string.field_email) else binding)
            ToolButton(labelText, true) {
                operationTitle = labelText; operation = UserOperation(row.recordId(), "unbind", binding = binding)
            }
        }
        Fetch(row, fetch = { service.providers(row) }) { providers ->
            for (provider in providers) {
                val labelText = str(R.string.unlink, provider.text("provider_name"))
                ToolButton(labelText, true, provider.optLong("provider_id") > 0) {
                    operationTitle = labelText; operation = UserOperation(row.recordId(), "oauth", provider = provider.optLong("provider_id"))
                }
            }
        }
    }
    val commands = buildMap {
        if (row.enabled(USERS)) put("disable", str(R.string.disable)) else put("enable", str(R.string.enable))
        if (user.root) {
            if (row.optInt("role") == 10) put("demote", str(R.string.demote)) else put("promote", str(R.string.promote))
        }
        put("reset_passkey", str(R.string.reset_passkey))
        put("2fa", str(R.string.disable_2fa))
        put("delete", str(R.string.delete))
    }
    FormPanel {
        for ((key, title) in commands) OutlinedButton(onClick = { operationTitle = title; operation = UserOperation(row.recordId(), key) },
            enabled = !action.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(title, color = if (key == "delete") colors.error else colors.primary)
        }
    }
    operation?.let { op -> VerifyOperation(service, action, op, operationTitle, name) { operation = null } }
}

@Composable internal fun VerifyOperation(service: Management, action: ActionState, op: VerifiedOperation, title: String, name: String, dismiss: () -> Unit) {
    val confirm = str(when {
        op is ChannelKeyRead -> R.string.confirm_key_read
        op is UserOperation && op.action == "delete" -> R.string.confirm_removal
        else -> R.string.confirm_account
    }, name)
    AlertDialog(onDismissRequest = dismiss, title = { Text("$title · $name") },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn), text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Fetch(op, fetch = { service.verification(op) }) { requirements ->
                    if (requirements.methods.isEmpty()) Text(str(R.string.advanced_verify))
                    else {
                        var method by remember { mutableStateOf(requirements.methods.first()) }
                        var secret by remember(method) { mutableStateOf("") }
                        val names = mapOf("password" to str(R.string.password), "session" to str(R.string.session_verify), "2fa" to str(R.string.code))
                        Picker(str(R.string.security), method, names.filterKeys { it in requirements.methods }) { method = it }
                        if (method != "session") FormInput(names.getValue(method), secret, "verify_input", secret = true) { secret = it }
                        Primary(title, false, method == "session" || secret.isNotBlank()) {
                            val credential = secret
                            secret = ""
                            dismiss()
                            action.ask(title, confirm, op is UserOperation && op.action != "enable") {
                                val result = service.verifyAndExecute(op, requirements, method, credential)
                                if (op is ChannelKeyRead) {
                                    action.revealedKey = result.getJSONObject("data").text("key").ifBlank { throw ApiError(Problem.RESPONSE) }
                                    action.remain = true
                                }
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = dismiss) { Text(str(R.string.cancel)) } })
}

@Composable private fun PermissionEditor(service: Management, row: JSONObject, apply: (UserOperation, String) -> Unit) {
    val label = str(R.string.permissions)
    Disclosure(label) {
        Fetch(row, fetch = { service.permissionCatalog() }) { resources ->
            val grants = row.optJSONObject("admin_permissions")
            val edits = remember(resources) { mutableStateMapOf<Pair<String, String>, Boolean>() }
            val names = mapOf("read" to str(R.string.read_permission), "write" to str(R.string.write_permission),
                "operate" to str(R.string.operate_permission), "sensitive_write" to str(R.string.sensitive_permission),
                "secret_view" to str(R.string.secret_permission), "bind" to str(R.string.bind_permission))
            var complete = grants != null && resources.isNotEmpty()
            for (resource in resources) {
                val key = resource.text("resource")
                Text(when (key) { "channel" -> str(R.string.channels); "task_plugin" -> str(R.string.plugins)
                    "audit" -> str(R.string.all_audit); else -> resource.text("label_key") }, style = type.titleMedium)
                for (item in resource.optJSONArray("actions").objects()) {
                    val op = item.text("action")
                    val original = grants?.optJSONObject(key)?.opt(op) as? Boolean
                    if (original == null) complete = false
                    ToggleLine(names[op] ?: item.text("label_key"), edits[key to op] ?: (original == true)) { enabled ->
                        if (enabled == original) edits.remove(key to op) else edits[key to op] = enabled
                    }
                }
            }
            if (!complete) Text(str(R.string.advanced_verify))
            Primary(str(R.string.save), enabled = complete && edits.isNotEmpty()) {
                val body = JSONObject(row.toString())
                body.remove("password")
                for ((permission, enabled) in edits) body.getJSONObject("admin_permissions").getJSONObject(permission.first).put(permission.second, enabled)
                apply(UserOperation(row.recordId(), "update", body), label)
            }
        }
    }
}

@Composable private fun ResetPlan(service: Management, action: ActionState, plan: Long, user: Long?, name: String) {
    var advance by remember { mutableStateOf(false) }
    val title = str(if (user == null) R.string.reset_all_plan else R.string.reset_plan)
    val schedule = str(R.string.advance)
    val message = str(R.string.confirm_action, title, "$name · ${str(R.string.plan_number)} $plan") + "\n$schedule: " + str(if (advance) R.string.enabled else R.string.disabled)
    ToggleLine(schedule, advance) { advance = it }
    ToolButton(title, true, plan > 0) { action.ask(title, message, true) { service.resetSubscriptions(plan, user, advance) } }
}

@Composable private fun UserSubscriptions(service: Management, row: JSONObject, action: ActionState) {
    Disclosure(str(R.string.subscriptions)) {
        Fetch(row, fetch = { service.subscriptions(row) }) { entries ->
            if (entries.isEmpty()) Empty()
            for (entry in entries) {
                val plan = entry.optLong("plan_id")
                val title = "${row.title(USERS)} · #${entry.recordId()}"
                HorizontalDivider()
                Text(title, style = type.titleMedium)
                PairLine(str(R.string.plan_number), plan.toString())
                PairLine(str(R.string.status), entry.text("status"))
                PairLine(str(R.string.spent), "${entry.text("amount_used")} / ${entry.text("amount_total")}")
                PairLine(str(R.string.sub_end), dateTime(entry.optLong("end_time")))
                if (entry.text("status") == "active") {
                    ResetPlan(service, action, plan, row.recordId(), row.title(USERS))
                    val end = str(R.string.invalidate)
                    val message = str(R.string.confirm_action, end, title)
                    ToolButton(end, true) { action.ask(end, message, true) { service.endSubscription(entry, false) } }
                }
                val delete = str(R.string.delete)
                val message = str(R.string.confirm_removal, title)
                ToolButton(delete, true) { action.ask(delete, message, true) { service.endSubscription(entry, true) } }
            }
        }
    }
}
