package peak.chao.newapi.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as str
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*

@Composable internal fun SecretOption(service: Management, key: String, action: ActionState) {
    var secret by remember(key) { mutableStateOf("") }
    val title = str(R.string.save)
    val message = str(R.string.confirm_option, key)
    FormPanel {
        Text(key, style = type.titleLarge)
        Text(str(R.string.secret_write_hint), style = type.bodyMedium, color = colors.onSurfaceVariant)
        FormInput(str(R.string.secret_value), secret, "secret_value", secret = true, multiline = key.contains("private", true)) { secret = it }
        Primary(title, action.busy, secret.isNotBlank()) {
            val value = secret
            action.ask(title, message, true) { secret = ""; service.replaceSecret(key, value) }
        }
    }
}

@Composable internal fun ConnectionTest(service: Management, action: ActionState) {
    val title = str(R.string.io_test)
    val message = str(R.string.confirm_action, title, "io.net")
    val success = str(R.string.io_ok)
    ToolButton(title) {
        action.ask(title, message) {
            service.call("api/deployments/settings/test-connection", "POST")
            action.notice = success
            action.remain = true
        }
    }
}

@Composable internal fun PasskeyDomains(service: Management, action: ActionState) {
    Disclosure(str(R.string.passkey_domains)) {
        Fetch(service, action, fetch = {
            val settings = service.call().getJSONArray("data").objects().associate { it.text("key") to it.text("value") }
            domainFields.associateWith { settings["passkey.$it"].orEmpty() }
        }) { initial ->
            val values = remember(initial) { mutableStateMapOf<String, String>().apply { putAll(initial) } }
            var preview by remember { mutableStateOf<JSONObject?>(null) }
            val labels = listOf(R.string.passkey_rpid, R.string.passkey_legacy, R.string.passkey_origins)
            domainFields.forEachIndexed { index, key ->
                FormInput(str(labels[index]), values.getValue(key), "domain_$key") { values[key] = it; preview = null }
            }
            val proposed = values.toMap()
            val check = str(R.string.passkey_preview)
            val hint = str(R.string.confirm_action, check, proposed.getValue("rp_id"))
            ToolButton(check, enabled = proposed != initial) {
                action.ask(check, hint) { preview = service.passkeyDomains(proposed); action.remain = true }
            }
            preview?.let { impact ->
                val removed = impact.optJSONArray("removed_rp_ids").strings().joinToString()
                val message = str(R.string.passkey_impact, impact.optLong("affected_credentials"), impact.optLong("unknown_credentials"))
                PairLine(str(R.string.passkey_rpid), impact.text("effective_rp_id"))
                if (removed.isNotEmpty()) PairLine(str(R.string.passkey_removal), removed)
                Text(message, color = if (impact.optBoolean("confirmation_required")) colors.error else colors.onSurfaceVariant)
                val confirmation = impact.text("removal_confirmation")
                val save = str(R.string.save)
                val prompt = str(R.string.confirm_option, str(R.string.passkey_domains)) + "\n$message\n$removed"
                Primary(save, action.busy, confirmation.isNotBlank()) {
                    action.ask(save, prompt, removed.isNotBlank()) { preview = null; service.passkeyDomains(proposed, confirmation) }
                }
            }
        }
    }
}

@Composable internal fun OAuthForm(service: Management, row: JSONObject?, action: ActionState) {
    val labels = linkedMapOf("name" to R.string.name, "slug" to R.string.oauth_slug, "icon" to R.string.icon_name,
        "client_id" to R.string.oauth_client, "client_secret" to if (row == null) R.string.oauth_secret else R.string.oauth_secret_change,
        "well_known" to R.string.oauth_well_known, "authorization_endpoint" to R.string.oauth_authorize,
        "token_endpoint" to R.string.oauth_token, "user_info_endpoint" to R.string.oauth_info, "scopes" to R.string.oauth_scopes,
        "user_id_field" to R.string.oauth_id_field, "username_field" to R.string.oauth_username_field,
        "display_name_field" to R.string.oauth_display_field, "email_field" to R.string.oauth_email_field,
        "access_policy" to R.string.oauth_policy, "access_denied_message" to R.string.oauth_denial)
    val values = remember(row) {
        mutableStateMapOf<String, String>().apply {
            for (key in labels.keys) put(key, if (key == "client_secret") "" else row?.text(key).orEmpty())
            if (row == null) putAll(mapOf("user_id_field" to "sub", "username_field" to "preferred_username", "email_field" to "email",
                "display_name_field" to "name", "scopes" to "openid profile email"))
        }
    }
    var enabled by remember(row) { mutableStateOf(row?.optBoolean("enabled") ?: false) }
    var style by remember(row) { mutableStateOf(row?.text("auth_style").orEmpty().ifBlank { "0" }) }
    FormPanel {
        ToggleLine(str(R.string.enabled), enabled) { enabled = it }
        var valid = true
        for ((key, label) in labels) {
            val value = values.getValue(key)
            val correct = when (key) {
                "name", "client_id", "user_id_field" -> value.isNotBlank()
                "client_secret" -> row != null || value.isNotBlank()
                "slug" -> value.matches(Regex("[a-z0-9-]+"))
                "well_known" -> value.isBlank() || validHttpsEndpoint(value)
                "access_policy" -> value.isBlank() || validDocument(value)
                in oauthEndpoints -> validHttpsEndpoint(value)
                else -> true
            }
            if (!correct) valid = false
            FormInput(str(label), value, "oauth_$key", secret = key == "client_secret", multiline = key == "access_policy",
                invalid = !correct && value.isNotEmpty()) { values[key] = it }
            if (key == "well_known" && value.isNotBlank()) {
                val discover = str(R.string.oauth_discovery)
                val prompt = str(R.string.confirm_action, discover, value)
                ToolButton(discover, enabled = correct) {
                    action.ask(discover, prompt) {
                        val metadata = service.call("api/custom-oauth-provider/discovery", "POST", body = JSONObject().put("well_known_url", value))
                            .getJSONObject("data").getJSONObject("discovery")
                        for (field in oauthEndpoints) {
                            val url = metadata.text(if (field == "user_info_endpoint") "userinfo_endpoint" else field)
                            if (validHttpsEndpoint(url)) values[field] = url
                        }
                        action.remain = true
                    }
                }
            }
        }
        Picker(str(R.string.oauth_style), style, mapOf("0" to str(R.string.oauth_auto), "1" to str(R.string.oauth_params),
            "2" to str(R.string.oauth_header))) { style = it }
        val save = str(if (row == null) R.string.create else R.string.save)
        val prompt = str(R.string.confirm_change, values["name"].orEmpty())
        Primary(save, action.busy, valid && style in listOf("0", "1", "2")) {
            val body = JSONObject(values.toMap()).put("enabled", enabled).put("auth_style", style.toInt())
            action.ask(save, prompt) { service.save(row, body) }
        }
        if (row != null) {
            val delete = str(R.string.delete)
            val question = str(R.string.confirm_removal, row.text("name"))
            ToolButton(delete, true) { action.ask(delete, question, true) { service.delete(row) } }
        }
    }
}
