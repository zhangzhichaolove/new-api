package peak.chao.newapi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*

@Composable internal fun SearchField(label: String, applied: String, search: (String) -> Unit) {
    var value by rememberSaveable(applied) { mutableStateOf(applied) }
    val focus = LocalFocusManager.current
    fun submit() { focus.clearFocus(); search(value.trim()) }
    OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth(), singleLine = true, shape = fieldShape,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface, focusedContainerColor = colors.surface,
            unfocusedBorderColor = colors.outlineVariant),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { submit() }),
        placeholder = { Text(label) }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, trailingIcon = {
            if (value.isNotEmpty() && value == applied) IconButton(onClick = { value = ""; submit() }) { Icon(Icons.Rounded.Close, str(R.string.close)) }
            else IconButton(onClick = { submit() }) { Icon(Icons.AutoMirrored.Rounded.ArrowForwardIos, str(R.string.search), Modifier.size(18.dp)) }
        })
}

@Composable internal fun Records(api: Gateway, kind: CollectionKind, revision: Int,
                                 filters: Map<String, String> = emptyMap(), row: @Composable (JSONObject) -> Unit) {
    var page by rememberSaveable(kind, filters) { mutableIntStateOf(1) }
    Panel {
        Fetch(kind, filters, page, revision, fetch = { api.page(kind, page, filters) }) { data ->
            if (data.items.isEmpty()) Empty()
            data.items.forEachIndexed { i, item ->
                if (i > 0) Rule()
                key(item.optString("id"), i) { row(item) }
            }
            if (page > 1 || data.total > 20) {
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = page > 1, onClick = { page-- }) { Text(str(R.string.previous)) }
                    Text(str(R.string.page, page, data.total), style = type.bodySmall, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    TextButton(enabled = page.toLong() * 20 < data.total, onClick = { page++ }) { Text(str(R.string.next)) }
                }
            }
        }
    }
}

@Composable internal fun Logs(api: Gateway, site: Site, user: Account, back: () -> Unit) {
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    Header(str(R.string.logs), back) { IconButton(onClick = { revision++ }) { Icon(Icons.Rounded.Refresh, str(R.string.refresh)) } }
    ScrollPage {
        SearchField(str(R.string.search_model), query) { query = it }
        Choices(listOf(str(R.string.all), str(R.string.consume), str(R.string.error), str(R.string.refund)), filter) { filter = it }
        val params = buildMap {
            if (filter > 0) put("type", listOf(0, 2, 5, 6)[filter].toString())
            if (query.isNotBlank()) put("model_name", query)
        }
        LogTools(api, site, user, false, params, revision)
        Records(api, CollectionKind.LOGS, revision, params) { LogRow(site, it) }
    }
}

@Composable internal fun LogRow(site: Site, item: JSONObject, admin: Boolean = false) {
    var details by remember { mutableStateOf(false) }
    val kind = item.optInt("type")
    val name = str(logKindLabel(kind))
    val model = item.optString("model_name")
    val stamp = item.optLong("created_at")
    val qty = item.optLong("quota")
    val cost = site.amount(qty)
    val icon = when (kind) {
        1, 6 -> Icons.Rounded.Savings
        2 -> Icons.Rounded.Bolt
        5 -> Icons.Rounded.ErrorOutline
        else -> Icons.Rounded.Info
    }
    Entry(icon, model.ifBlank { name }, "${dateTime(stamp)}  ·  $name", if (kind == 2 || qty != 0L) cost else null,
        good = kind == 6 || kind == 1, warning = kind == 5) { details = true }
    if (details) AlertDialog(onDismissRequest = { details = false }, title = { Text(str(R.string.log_details)) },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PairLine(str(R.string.time), dateTime(stamp, "yyyy-MM-dd HH:mm:ss"))
                    PairLine(str(R.string.status), name)
                    if (admin) for (key in listOf("username", "user_id", "group", "channel", "upstream_request_id", "ip")) {
                        if (item.text(key).isNotBlank()) PairLine(fieldLabel(key), item.text(key))
                    }
                    if (admin) item.config("other")?.optJSONObject("admin_info")?.optJSONObject("quota_saturation")?.let { cap ->
                        Text(str(R.string.quota_capped), color = colors.error)
                        PairLine(cap.text("kind") + " · " + cap.text("op"), "${cap.text("original")} → ${cap.text("clamped")}")
                    }
                    if (model.isNotBlank()) PairLine(str(R.string.model), model)
                    if (item.optString("token_name").isNotBlank()) PairLine(str(R.string.key), item.optString("token_name"))
                    PairLine(str(R.string.cost), cost)
                    if (kind == 2) {
                        PairLine(str(R.string.input), number(item.optLong("prompt_tokens")))
                        PairLine(str(R.string.output), number(item.optLong("completion_tokens")))
                        PairLine(str(R.string.latency), str(R.string.seconds, item.optLong("use_time")))
                    }
                    if (item.optString("request_id").isNotBlank()) PairLine("ID", item.optString("request_id"))
                    val detail = remember(item) { logDescription(item.optString("content")) }
                    if (detail.isNotBlank()) Text(detail, Modifier.padding(top = 12.dp), style = type.bodyMedium)
                }
            }
        }, confirmButton = { TextButton(onClick = { details = false }) { Text(str(R.string.close)) } })
}

// Recent servers serialize common.Message arrays; older log entries contain plain text.
internal fun logDescription(content: String): String {
    if (!content.trimStart().startsWith('[')) return content
    val entries = runCatching { JSONArray(content).objects() }.getOrNull() ?: return content
    val placeholder = Regex("""\{\{([^{}]+)}}""")
    return entries.joinToString("\n") { entry ->
        val params = entry.optJSONObject("params")
        placeholder.replace(entry.optString("key")) { match ->
            params?.opt(match.groupValues[1])?.toString() ?: match.value
        }
    }
}

internal fun logKindLabel(kind: Int) = when (kind) {
    1 -> R.string.topup; 2 -> R.string.consume; 3 -> R.string.management; 4 -> R.string.system
    5 -> R.string.error; 6 -> R.string.refund; 7 -> R.string.login; else -> R.string.other
}
