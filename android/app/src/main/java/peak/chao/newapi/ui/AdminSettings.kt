package peak.chao.newapi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*

@Composable internal fun optionLabel(key: String): String = when (key) {
    "monitor_setting.monitor_success_only" -> str(R.string.monitor_success)
    "SMTPServer" -> str(R.string.mail_server)
    "SMTPPort" -> str(R.string.mail_port)
    "SMTPAccount" -> str(R.string.mail_account)
    "SMTPFrom", "ResendFrom" -> str(R.string.mail_sender)
    "EmailProvider" -> str(R.string.mail_provider)
    "EmailDomainWhitelist" -> str(R.string.email_domains)
    "passkey.enabled" -> str(R.string.passkey_enabled)
    "TurnstileCheckEnabled" -> str(R.string.turnstile_enabled)
    "model_deployment.ionet.enabled" -> str(R.string.io_enabled)
    "model_square_setting.sort_mode" -> str(R.string.market_sort)
    "model_square_setting.sort_days" -> str(R.string.market_days)
    "model_square_setting.sort_models" -> str(R.string.market_models)
    "SystemName" -> str(R.string.site_name)
    "HeaderNavModules" -> str(R.string.header_nav)
    "SidebarModulesAdmin" -> str(R.string.sidebar_nav)
    "Notice" -> str(R.string.notice)
    "Logo" -> str(R.string.site_logo)
    "ServerAddress" -> str(R.string.site_address)
    "GroupRatio" -> str(R.string.group_ratio)
    "RetryTimes" -> str(R.string.retries)
    "RegisterEnabled" -> str(R.string.allow_register)
    "PasswordLoginEnabled" -> str(R.string.pass_login)
    "PasswordRegisterEnabled" -> str(R.string.pass_register)
    "EmailVerificationEnabled" -> str(R.string.email_confirm)
    "QuotaForNewUser" -> str(R.string.quota_new)
    "USDExchangeRate" -> str(R.string.currency_rate)
    "QuotaPerUnit" -> str(R.string.quota_unit)
    "Footer" -> str(R.string.site_footer)
    "About" -> str(R.string.about_site)
    "HomePageContent" -> str(R.string.home_content)
    "AutomaticDisableChannelEnabled" -> str(R.string.channel_disable)
    "AutomaticEnableChannelEnabled" -> str(R.string.channel_enable)
    "general_setting.quota_display_type" -> str(R.string.currency_setting)
    "ChannelDisableThreshold" -> str(R.string.channel_timeout)
    "log_setting.user_export_enabled" -> str(R.string.export_enabled)
    "log_setting.max_range_days" -> str(R.string.log_days)
    "TaskPluginEnabled" -> str(R.string.plugins)
    "LogConsumeEnabled" -> str(R.string.allow_logs)
    "AutomaticRetryStatusCodes" -> str(R.string.retry_status)
    "AutomaticDisableStatusCodes" -> str(R.string.ban_status)
    "AutomaticDisableKeywords" -> str(R.string.ban_keywords)
    "TopUpLink" -> str(R.string.wallet_address)
    else -> ""
}

@Composable internal fun OptionForm(service: Management, row: JSONObject, action: ActionState) {
    val key = row.getString("key")
    if (key in writeOnlyOptions) {
        SecretOption(service, key, action)
        return
    }
    val initial = row.text("value")
    var text by remember { mutableStateOf(initial) }
    val isJson = initial.trimStart().let { it.startsWith('{') || it.startsWith('[') } || key in listOf("HeaderNavModules", "SidebarModulesAdmin")
    val valid = if (key == "log_setting.max_range_days") (text.toIntOrNull() ?: 0) > 0
        else if (key == "SMTPPort") text.toIntOrNull() in 1..65535
        else if (key in setOf("oidc.authorization_endpoint", "oidc.user_info_endpoint", "oidc.token_endpoint", "oidc.well_known")) text.isEmpty() || validHttpsEndpoint(text)
        else if (isJson) validDocument(text) && (key !in listOf("HeaderNavModules", "SidebarModulesAdmin") || text.trimStart().startsWith('{'))
        else if (initial.isNotBlank() && initial.toDoubleOrNull() != null) text.toDoubleOrNull()?.isFinite() == true else true
    val title = optionLabel(key).ifBlank { key }
    val save = str(R.string.save)
    val message = str(R.string.confirm_option, key)
    FormPanel {
        Text(title, style = type.titleLarge)
        if (title != key) Text(key, style = type.bodySmall, color = colors.onSurfaceVariant)
        if (key == "EmailProvider") Picker(title, text, mapOf("smtp" to "SMTP", "resend" to "Resend")) { text = it }
        else if (initial == "true" || initial == "false") ToggleLine(str(R.string.enabled), text == "true") { text = it.toString() }
        else {
            if (key == "HeaderNavModules" && (valid || text.isBlank())) {
                for ((section, label) in listOf("pricing" to R.string.market, "modelMonitor" to R.string.monitor, "rankings" to R.string.nav_rankings)) {
                    val current = if (text.isBlank()) JSONObject() else JSONObject(text)
                    val access = current.optJSONObject(section)
                    val raw = if (access == null) current.opt(section) else access.opt("enabled")
                    val on = raw?.toString()?.lowercase() !in listOf("false", "0")
                    ToggleLine(str(label), on) { enabled ->
                        current.put(section, (access ?: JSONObject()).put("enabled", enabled))
                        text = current.toString()
                    }
                    if (on) {
                        ToggleLine(str(R.string.require_auth, str(label)), access?.text("requireAuth") in listOf("true", "1")) { enabled ->
                            current.put(section, (access ?: JSONObject()).put("enabled", true).put("requireAuth", enabled))
                            text = current.toString()
                        }
                    }
                    if (section == "modelMonitor" && on) {
                        ToggleLine(str(R.string.monitor_all), access?.text("showAll") in listOf("true", "1")) { enabled ->
                            current.put(section, (access ?: JSONObject()).put("enabled", true).put("showAll", enabled))
                            text = current.toString()
                        }
                        ToggleLine(str(R.string.root_only), access?.text("adminOnly") in listOf("true", "1")) { enabled ->
                            current.put(section, (access ?: JSONObject()).put("enabled", true).put("adminOnly", enabled))
                            text = current.toString()
                        }
                    }
                }
                val header = if (text.isBlank()) JSONObject() else JSONObject(text)
                for ((name, label) in mapOf("home" to R.string.nav_home, "console" to R.string.navigation_console,
                    "docs" to R.string.nav_docs, "about" to R.string.about_site)) {
                    ToggleLine(str(label), flag(header.opt(name), true)) { text = header.put(name, it).toString() }
                }
            }
            if (key == "SidebarModulesAdmin" && (valid || text.isBlank())) {
                val current = if (text.isBlank()) JSONObject() else JSONObject(text)
                val sections = mapOf("admin" to R.string.navigation_admin, "console" to R.string.navigation_console,
                    "personal" to R.string.navigation_personal, "chat" to R.string.navigation_chat)
                for ((section, label) in sections) {
                    val group = current.optJSONObject(section) ?: JSONObject()
                    val on = flag(current.opt(section), true) && flag(group.opt("enabled"), true)
                    ToggleLine(str(label), on) { current.put(section, group.put("enabled", it)); text = current.toString() }
                    if (on) {
                        val modules = when (section) {
                            "admin" -> mapOf("channel" to R.string.channels, "models" to R.string.model_admin, "user" to R.string.users,
                                "setting" to R.string.system_options, "redemption" to R.string.codes, "subscription" to R.string.plans)
                            "personal" -> mapOf("topup" to R.string.wallet, "personal" to R.string.nav_profile, "security" to R.string.nav_security)
                            "chat" -> mapOf("chat" to R.string.chat, "playground" to R.string.nav_playground)
                            else -> mapOf("detail" to R.string.home, "token" to R.string.tokens, "log" to R.string.logs,
                                "audit" to R.string.audit, "midjourney" to R.string.drawings, "task" to R.string.all_tasks)
                        }
                        for ((module, description) in modules) {
                            ToggleLine("    " + str(description), flag(group.opt(module), true)) {
                                current.put(section, group.put(module, it)); text = current.toString()
                            }
                        }
                    }
                }
            }
            var raw by remember { mutableStateOf(false) }
            val nav = key in listOf("HeaderNavModules", "SidebarModulesAdmin")
            if (nav) TextButton(onClick = { raw = !raw }) { Text(str(R.string.more_fields)) }
            if (!nav || raw || (!valid && text.isNotBlank())) FormInput(str(R.string.value), text, "option_value", multiline = true, invalid = !valid && text.isNotEmpty()) { text = it }
        }
        Primary(save, action.busy, valid && text != initial) { action.ask(save, message) { service.updateOption(key, text, initial) } }
    }
}

private const val MODE = "billing_setting.billing_mode"
private const val EXPRESSION = "billing_setting.billing_expr"
private const val PLUGINS = "billing_setting.plugin_billing_expr"
private val ratios = linkedMapOf("ModelRatio" to R.string.model_ratio, "CompletionRatio" to R.string.output_ratio,
    "CacheRatio" to R.string.cache_ratio, "CreateCacheRatio" to R.string.cache_write, "ImageRatio" to R.string.image_ratio,
    "AudioRatio" to R.string.audio_ratio, "AudioCompletionRatio" to R.string.audio_output_ratio)

@Composable internal fun priceSummary(data: JSONObject): String = when {
    data.text(MODE) == "tiered_expr" -> str(R.string.dynamic_price)
    data.has("ModelPrice") -> str(R.string.call_price, data.text("ModelPrice"))
    data.has("ModelRatio") -> str(R.string.model_ratio) + " × " + data.text("ModelRatio")
    else -> str(R.string.inherited)
}

// A missing override inherits the server default; zero is an explicit free price.
internal fun priceDraft(mode: Int, fields: Map<String, String>, original: JSONObject): JSONObject? {
    val prices = JSONObject().put(MODE, if (mode == 2) "tiered_expr" else "ratio")
    if (original.has(PLUGINS)) prices.put(PLUGINS, original.get(PLUGINS))
    val keys = when (mode) {
        0 -> ratios.keys
        1 -> setOf("ModelPrice")
        2 -> ratios.keys + "ModelPrice"
        else -> return null
    }
    for (key in keys) {
        val value = fields[key]?.trim().orEmpty()
        if (value.isEmpty()) continue
        val n = value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        if (n == 0.0 && value.toBigDecimalOrNull()?.signum() != 0) return null
        prices.put(key, n)
    }
    if (mode == 2) {
        val expr = fields[EXPRESSION]?.trim().orEmpty()
        if (expr.isEmpty()) return null
        prices.put(EXPRESSION, expr)
    }
    if (mode == 1 && !prices.has("ModelPrice")) return null
    if (mode == 0 && ratios.keys.none { prices.has(it) } && (prices.optJSONObject(PLUGINS)?.length() ?: 0) == 0) return null
    return prices
}

@Composable internal fun PriceForm(service: Management, row: JSONObject?, action: ActionState) {
    if (row != null) PriceEditor(service, row, action) else {
        var name by remember { mutableStateOf("") }
        SearchField(str(R.string.exact_model), name) { name = it }
        if (name.isNotBlank()) Fetch(name, fetch = { service.priceEntry(name) }) { entry ->
            key(name) { PriceEditor(service, entry, action) }
        }
    }
}

@Composable private fun PriceEditor(service: Management, entry: JSONObject, action: ActionState) {
    val name = entry.text("model_name")
    if (name.isBlank() || entry.text("version").isBlank()) {
        Failure(ApiError(Problem.RESPONSE))
        return
    }
    val configured = remember(entry) { entry.optJSONObject("configured") ?: JSONObject() }
    val effective = remember(entry) { entry.optJSONObject("effective") ?: JSONObject() }
    var mode by remember { mutableIntStateOf(when {
        effective.text(MODE) == "tiered_expr" -> 2
        effective.has("ModelPrice") -> 1
        else -> 0
    }) }
    val fields = remember(entry) {
        mutableStateMapOf<String, String>().apply {
            for (k in ratios.keys + listOf("ModelPrice", EXPRESSION)) put(k, configured.text(k))
            if (get(EXPRESSION).isNullOrBlank()) put(EXPRESSION, effective.text(EXPRESSION))
        }
    }
    val variants = remember(entry) {
        mutableStateMapOf<String, String>().apply {
            val saved = configured.optJSONObject(PLUGINS)
            saved?.keys()?.forEach { put(it, saved.text(it)) }
            val raw = entry.optJSONArray("plugin_variants")
            for (i in 0 until (raw?.length() ?: 0)) {
                val variant = raw?.optJSONObject(i) ?: continue
                val key = variant.text("plugin_key")
                if (key.isNotBlank() && key !in this) put(key, variant.text("configured"))
            }
        }
    }
    val overrides = JSONObject(variants.filterValues(String::isNotBlank))
    val current = JSONObject()
    if (overrides.length() > 0) current.put(PLUGINS, overrides)
    val draft = priceDraft(mode, fields, current)
    val snapshot = draft?.toString()
    var convert by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<String?>(null) }
    val save = str(R.string.save)
    val reset = str(R.string.reset_price)
    val resetHint = str(R.string.reset_price_hint, name)
    FormPanel {
        Text(name, style = type.titleLarge)
        PairLine(str(R.string.active_price), priceSummary(effective))
        Choices(listOf(str(R.string.ratio), str(R.string.per_call), str(R.string.formula)), mode) { mode = it; preview = null }
        Text(str(R.string.price_tip), style = type.bodyMedium, color = colors.onSurfaceVariant)
        if (mode == 2) {
            FormInput(str(R.string.formula), fields[EXPRESSION].orEmpty(), "formula", multiline = true) { fields[EXPRESSION] = it; preview = null }
        } else {
            val keys = if (mode == 0) ratios else mapOf("ModelPrice" to R.string.price_per_call)
            keys.forEach { (key, title) ->
                val value = fields[key].orEmpty()
                val fallback = effective.text(key)
                FormInput(str(title) + if (fallback.isEmpty()) "" else " · $fallback", value, key, number = true,
                    invalid = value.isNotBlank() && value.toDoubleOrNull()?.let { it.isFinite() && it >= 0.0 } != true) {
                    fields[key] = it; preview = null
                }
            }
        }
        if (variants.isNotEmpty()) {
            Text(str(R.string.plugin_price), style = type.titleMedium)
            for (key in variants.keys.sorted()) {
                FormInput(key, variants[key].orEmpty(), "price_plugin_$key", multiline = true) { variants[key] = it; preview = null }
            }
        }
        if (mode != 2 && draft != null) {
            TextButton(onClick = { convert = snapshot }) { Text(str(R.string.price_convert)) }
            if (convert != null && convert == snapshot) Fetch(snapshot, fetch = {
                val body = JSONObject().put("model_name", name).put("pricing", draft)
                service.call("api/option/model_pricing/convert", "POST", body = body).getJSONObject("data")
            }) { result ->
                val expression = result.text("expression")
                if (expression.isBlank()) Text(result.text("unsupported_reason").ifBlank { str(R.string.invalid_field) }, color = colors.error)
                else {
                    Text(expression, style = type.bodyMedium)
                    ToolButton(str(R.string.continue_action)) {
                        fields[EXPRESSION] = expression; mode = 2; convert = null; preview = null
                    }
                }
            }
        }
        Primary(str(R.string.preview_price), false, draft != null && !action.busy) { preview = snapshot }
        if (preview != null && preview == snapshot && draft != null) {
            Fetch(snapshot, fetch = { service.preview(name, draft) }) { result ->
                Text(str(R.string.preview_price), style = type.titleMedium)
                for (key in result.keys()) {
                    val label = ratios[key] ?: when (key) {
                        MODE -> R.string.price_mode; EXPRESSION -> R.string.formula; PLUGINS -> R.string.plugin_price
                        "ModelPrice" -> R.string.price_per_call; else -> null
                    }
                    PairLine(if (label == null) key else str(label), if (key == MODE) priceSummary(result) else result.text(key))
                }
                val message = str(R.string.confirm_change, name) + "\n" + priceSummary(result)
                Primary(save, action.busy) { action.ask(save, message) { service.changePrice(entry, draft, false) } }
            }
        }
        if (configured.length() > 0) TextButton(onClick = {
            action.ask(reset, resetHint, true) { service.changePrice(entry, JSONObject(), true) }
        }, enabled = !action.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(reset, color = colors.error) }
    }
}

@Composable internal fun PriceSync(service: Management, action: ActionState) {
    Disclosure(str(R.string.price_sync)) {
        Fetch(service, fetch = { service.call("api/ratio_sync/channels").optJSONArray("data").objects() }) { sources ->
            if (sources.isEmpty()) { Empty(); return@Fetch }
            var source by remember { mutableStateOf(sources.first()) }
            var differences by remember { mutableStateOf<List<PriceCandidate>?>(null) }
            val choices = sources.associate { it.text("id") to "${it.text("name")} · ${it.text("id")}" }
            Picker(str(R.string.price_source), source.text("id"), choices) { id ->
                source = sources.first { it.text("id") == id }; differences = null
            }
            val compare = str(R.string.compare_prices)
            val message = str(R.string.compare_hint, source.text("name"))
            ToolButton(compare) {
                action.ask(compare, message) {
                    differences = null
                    differences = service.comparePrices(source)
                    action.remain = true
                }
            }
            differences?.let { rows ->
                if (rows.isEmpty()) { Empty(str(R.string.sync_empty)); return@let }
                val selected = remember(rows) { mutableStateMapOf<String, Boolean>() }
                var search by remember(rows) { mutableStateOf("") }
                var page by remember(rows, search) { mutableIntStateOf(0) }
                val filtered = remember(rows, search) { rows.filter { it.name.contains(search, true) } }
                SearchField(str(R.string.search_model), search) { search = it }
                for (item in filtered.drop(page * PAGE_SIZE).take(PAGE_SIZE)) {
                    val price = item.change.getJSONObject("pricing")
                    ToggleLine(item.name, selected[item.name] == true) { selected[item.name] = it }
                    Text("${priceSummary(item.original)} → ${priceSummary(price)}", style = type.bodyMedium, color = colors.primary)
                    for (key in ratios.keys + listOf("ModelPrice", EXPRESSION)) {
                        if (!price.has(key) && !item.original.has(key)) continue
                        val label = ratios[key] ?: if (key == EXPRESSION) R.string.formula else R.string.price_per_call
                        PairLine(str(label), "${item.original.text(key).ifEmpty { "—" }} → ${price.text(key).ifEmpty { "—" }}")
                    }
                }
                if (page > 0 || filtered.size > PAGE_SIZE) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { page-- }, enabled = page > 0) { Text(str(R.string.previous)) }
                    TextButton(onClick = { page++ }, enabled = filtered.size > (page + 1) * PAGE_SIZE) { Text(str(R.string.next)) }
                }
                val changes = rows.filter { selected[it.name] == true }
                val title = str(R.string.sync_apply)
                val prompt = str(R.string.confirm_change, str(R.string.selected_count, changes.size)) + "\n" + changes.take(8).joinToString("\n") { it.name }
                Primary("$title · ${changes.size}", action.busy, changes.isNotEmpty()) {
                    action.ask(title, prompt, true) { service.applyPrices(changes) }
                }
            }
        }
    }
}
