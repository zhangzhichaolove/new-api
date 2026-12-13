package peak.chao.newapi.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import peak.chao.newapi.data.Area.*

private val Area.label get() = when (this) {
    OAUTH -> R.string.oauth_providers
    PREFILLS -> R.string.prefills
    STATS -> R.string.admin_statistics; CHANNELS -> R.string.channels; USERS -> R.string.users; MODELS -> R.string.model_admin
    PRICES -> R.string.prices; OPTIONS -> R.string.system_options; VENDORS -> R.string.vendors
    CODES -> R.string.codes; PLANS -> R.string.plans; ORDERS -> R.string.orders
    LOGS -> R.string.all_logs; TASKS -> R.string.all_tasks; AUDIT -> R.string.all_audit
    MONITORS -> R.string.monitor_admin; DEPLOYMENTS -> R.string.deployments; DRAWINGS -> R.string.drawings
    PLUGINS -> R.string.plugins; PROCESSING -> R.string.processing; NODES -> R.string.nodes; JOBS -> R.string.jobs
}

private val Area.icon: ImageVector get() = when (this) {
    OAUTH -> Icons.Rounded.AccountCircle
    PREFILLS -> Icons.Rounded.Bookmarks
    STATS -> Icons.Rounded.Insights; CHANNELS -> Icons.Rounded.Hub; USERS -> Icons.Rounded.People; MODELS -> Icons.Rounded.Widgets
    PRICES -> Icons.Rounded.Sell; OPTIONS -> Icons.Rounded.Tune; VENDORS -> Icons.Rounded.Business
    CODES -> Icons.Rounded.Redeem; PLANS -> Icons.Rounded.Layers; ORDERS -> Icons.Rounded.Payments
    LOGS -> Icons.Rounded.History; TASKS -> Icons.Rounded.Checklist; AUDIT -> Icons.Rounded.Policy
    MONITORS -> Icons.Rounded.MonitorHeart; DEPLOYMENTS -> Icons.Rounded.CloudQueue; DRAWINGS -> Icons.Rounded.Palette
    PLUGINS -> Icons.Rounded.Extension; PROCESSING -> Icons.AutoMirrored.Rounded.AltRoute; NODES -> Icons.Rounded.Dns; JOBS -> Icons.Rounded.Schedule
}

private val adminGroups = listOf(
    R.string.admin_common to listOf(CHANNELS, USERS, MODELS, PRICES, OPTIONS),
    R.string.gateway_group to listOf(VENDORS, PREFILLS, MONITORS, DEPLOYMENTS),
    R.string.accounts_group to listOf(PLANS, CODES, ORDERS),
    R.string.operations_group to listOf(STATS, LOGS, AUDIT, TASKS, DRAWINGS),
    R.string.system to listOf(OAUTH, PLUGINS, PROCESSING, NODES, JOBS),
)

@Composable internal fun AdminCenter(api: Gateway, site: Site, user: Account, refreshSettings: suspend () -> Unit, back: () -> Unit) {
    var area by rememberSaveable { mutableStateOf<Area?>(null) }
    val menuScroll = rememberScrollState()
    val selected = area
    val exit = { area = null }
    BackHandler(selected != null) { exit() }
    if (selected != null && selected.allowed(site, user)) {
        key(selected, user.role) {
            AdminList(api, site, user, selected, refreshSettings, exit)
        }
        return
    }
    if (selected != null) LaunchedEffect(selected) { exit() }
    Header(str(R.string.admin), back)
    ScrollPage(menuScroll) {
        Panel {
            Entry(Icons.Rounded.VerifiedUser, site.name, api.server.address, str(if (user.root) R.string.root_role else R.string.staff_role), good = true)
        }
        AdminSections(site, user) { area = it }
    }
}

// Advanced server-specific tools and step-up verification run on the deployment itself, not in a token-injected WebView.
@Composable private fun WebConsole(api: Gateway, area: Area) {
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    IconButton(onClick = { confirm = true }) { Icon(Icons.Rounded.OpenInBrowser, str(R.string.web_admin)) }
    if (confirm) Confirm(str(R.string.web_admin), str(R.string.web_admin_hint, api.server.address), str(R.string.continue_action), { confirm = false }) {
        confirm = false
        try { context.startActivity(Intent(Intent.ACTION_VIEW, area.webAddress(api.server).toUri()).addCategory(Intent.CATEGORY_BROWSABLE)) }
        catch (_: ActivityNotFoundException) { Toast.makeText(context, R.string.no_browser, Toast.LENGTH_SHORT).show() }
    }
}

private fun Area.canCreate(user: Account) = when (this) {
    CHANNELS -> user.can("channel", "sensitive_write")
    OAUTH, USERS, MODELS, VENDORS, PREFILLS, CODES, PLANS, MONITORS, PRICES, PROCESSING, DEPLOYMENTS, PLUGINS -> true
    else -> false
}

@Composable private fun AdminList(api: Gateway, site: Site, user: Account, area: Area, refreshSettings: suspend () -> Unit, back: () -> Unit) {
    val service = remember(api, site, area) { Management(api, site, area) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var filters by remember { mutableStateOf(emptyMap<String, String>()) }
    var page by rememberSaveable(query, category, filters) { mutableIntStateOf(1) }
    var revision by remember { mutableIntStateOf(0) }
    var selection by remember { mutableStateOf<JSONObject?>(null) }
    var creating by remember { mutableStateOf(false) }
    val selected = selection
    val listState = rememberSaveableStateHolder()
    // Keep only this page in memory while a detail, create or sync screen is open.
    val records = remember(service, query, category, filters, page, revision) { mutableStateOf<Result<Page>?>(null) }
    val toolbar = remember(service, revision, query) { ActionState() }
    var batchMode by remember { mutableStateOf(false) }
    val checked = remember(service, revision, query, filters) { mutableStateMapOf<Long, String>() }
    var sync by remember { mutableStateOf(false) }
    BackHandler(batchMode || sync) { batchMode = false; sync = false; checked.clear() }
    ActionDialog(toolbar) { batchMode = false; sync = false; revision++ }
    if (sync) {
        Header(str(R.string.sync_models), { sync = false })
        ModelSyncScreen(service, toolbar)
        return
    }
    val scope = rememberCoroutineScope()
    var refreshError by remember { mutableStateOf<Exception?>(null) }
    val close: (Boolean) -> Unit = { saved ->
        selection = null
        if (saved) {
            if (creating && (query.isNotEmpty() || filters.isNotEmpty() || page != 1)) {
                query = ""
                filters = emptyMap()
                page = 1
                listState.removeState("list")
            }
            revision++
            if (area == OPTIONS) scope.launch {
                try { refreshSettings(); refreshError = null }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { refreshError = e }
            }
        }
        creating = false
    }
    if (creating || selected != null) {
        BackHandler { close(false) }
        if (selected != null && area == MODELS && selected.optLong("id") == 0L) {
            Header(str(R.string.add_record, str(area.label)), { close(false) })
            AdminEditor(service, site, user, null, close, selected.text("model_name"))
        } else if (selected != null) {
            Header(str(area.label), { close(false) }) { WebConsole(api, area) }
            Fetch(selected, fetch = { service.detail(selected) }) { row ->
                AdminEditor(service, site, user, row, close)
            }
        } else {
            Header(str(R.string.add_record, str(area.label)), { close(false) })
            AdminEditor(service, site, user, null, close)
        }
        return
    }
    if (area == DEPLOYMENTS) {
        var enabled by remember(service, revision) { mutableStateOf(false) }
        if (!enabled) {
            DataHeader(area.label, back, { revision++ }) { WebConsole(api, area) }
            Fetch(service, revision, fetch = { service.call("api/deployments/settings").getJSONObject("data") }) { settings ->
                if (settings.optBoolean("can_connect")) LaunchedEffect(settings) { enabled = true }
                else ScrollPage { FormPanel { Text(str(R.string.io_setup), style = type.bodyMedium) } }
            }
            return
        }
    }
    DataHeader(area.label, back, { revision++ }) {
        WebConsole(api, area)
        if (area.canCreate(user)) FilledIconButton(onClick = { creating = true }) { Icon(Icons.Rounded.Add, str(R.string.create)) }
    }
    if (area == STATS) {
        AdminStats(service, site, revision)
        return
    }
    listState.SaveableStateProvider("list") {
        val listScroll = key(query, category, filters, page) { rememberScrollState() }
        // A shorter loading or error layout must not clamp the saved list offset.
        val scroll = if (records.value?.isSuccess == true) listScroll else rememberScrollState()
        ScrollPage(scroll) {
            if (area == OPTIONS) Picker(str(R.string.system_options), category, mapOf("" to str(R.string.all), "site" to str(R.string.site_options),
                "policy" to str(R.string.request_policy), "auth" to str(R.string.auth_group), "wallet" to str(R.string.payment_options),
                "mail" to str(R.string.email_settings), "credentials" to str(R.string.secret_settings),
                "limit" to str(R.string.rate_limit), "model" to str(R.string.model_options), "other" to str(R.string.other_options))) { category = it }
            if (area == OPTIONS && category == "auth") PasskeyDomains(service, toolbar)
            if (area == OPTIONS && category == "model") ConnectionTest(service, toolbar)
            if (area == OPTIONS && category == "policy") AffinityCache(service, toolbar)
            AdminListTools(service, user, toolbar, batchMode, checked, { batchMode = it; checked.clear() }, { sync = true })
            AdminFilters(area, filters) { filters = it; page = 1 }
            refreshError?.let { Failure(it) }
            if (area != JOBS) {
                val label = when (area) {
                    AUDIT -> R.string.username; LOGS -> R.string.search_model; TASKS, DRAWINGS -> R.string.task_id
                    OPTIONS -> R.string.option_search; else -> R.string.search
                }
                SearchField(str(label), query) { query = it; page = 1 }
            }
            if (area == LOGS) {
                val params = if (query.isBlank()) filters else filters + ("model_name" to query)
                LogTools(api, site, user, true, params, revision)
            }
            Panel {
                FetchResult(records, fetch = { service.page(page, query, category, filters) }) { data ->
                    if (data.items.isEmpty()) Empty(if (query.isEmpty()) str(R.string.empty) else str(R.string.no_matches))
                    if (batchMode && data.items.isNotEmpty()) TextButton(onClick = {
                        data.items.filter { it.optLong("id") > 0 }.forEach { checked[it.optLong("id")] = it.title(area) }
                    }) { Text(str(R.string.select_page)) }
                    data.items.forEachIndexed { index, row ->
                        if (index > 0) Rule()
                        val id = row.optLong("id")
                        if (batchMode) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val toggle = { if (id in checked) checked.remove(id) else if (id > 0) checked[id] = row.title(area); Unit }
                                Checkbox(id in checked, { toggle() }, enabled = id > 0)
                                Box(Modifier.weight(1f)) { AdminRow(area, site, row, toggle) }
                            }
                        } else if (area == LOGS) LogRow(site, row, admin = true) else AdminRow(area, site, row) { selection = row }
                    }
                    if (page > 1 || data.total > PAGE_SIZE) {
                        HorizontalDivider(color = colors.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = page > 1, onClick = { page-- }) { Text(str(R.string.previous)) }
                            Text(str(R.string.page, page, data.total), Modifier.weight(1f), style = type.bodySmall,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            TextButton(enabled = page.toLong() * PAGE_SIZE < data.total, onClick = { page++ }) { Text(str(R.string.next)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun AdminRow(area: Area, site: Site, row: JSONObject, open: () -> Unit) {
    val meta = row.optJSONObject("meta")
    val sub = when (area) {
        STATS -> ""
        USERS -> "#${row.text("id")} · ${row.text("group")} · ${site.amount(row.optLong("quota"))}"
        CHANNELS -> "${row.text("group")} · ${row.text("models").take(90)}"
        MODELS -> row.text("description").ifBlank { row.text("tags") }
        OAUTH -> row.text("slug")
        PREFILLS -> row.text("description").ifBlank { row.text("type") }
        VENDORS -> str(R.string.model_count, row.optInt("model_count"))
        MONITORS -> dateTime(row.optLong("created_time"))
        CODES -> site.amount(row.optLong("quota"))
        ORDERS -> "${row.text("payment_method")} · ${row.text("money")}"
        PLANS -> "USD ${row.text("price_amount")} · ${site.amount(row.optLong("total_amount"))}"
        DEPLOYMENTS -> row.text("hardware_info")
        AUDIT -> "${row.text("username")} · ${dateTime(row.optLong("created_at"))}"
        TASKS, DRAWINGS -> row.text("task_id").ifEmpty { row.text("mj_id") }
        PRICES -> priceSummary(row.optJSONObject("effective") ?: JSONObject())
        OPTIONS -> if (optionLabel(row.text("key")).isNotBlank()) row.text("key") else ""
        PLUGINS -> "${meta?.text("key")} · ${meta?.text("version")}"
        PROCESSING -> row.text("plugin")
        NODES -> row.optJSONObject("info")?.optJSONObject("runtime")?.text("version").orEmpty()
        JOBS -> dateTime(row.optLong("created_at"))
        LOGS -> ""
    }
    val state = when (area) {
        CHANNELS, USERS, MODELS, PLANS, CODES, MONITORS, PLUGINS, PROCESSING, OAUTH -> str(when {
            area == MODELS && row.optLong("id") == 0L -> R.string.add_metadata
            area == CODES && row.optInt("status") == 3 -> R.string.redeemed
            row.enabled(area) -> R.string.enabled
            else -> R.string.disabled
        })
        OPTIONS -> if (row.text("value") in listOf("true", "false")) str(if (row.optBoolean("value")) R.string.enabled else R.string.disabled) else null
        else -> row.text("status").ifBlank { null }
    }
    val heading = if (area == OPTIONS) optionLabel(row.text("key")).ifBlank { row.title(area) } else row.title(area)
    Entry(area.icon, heading, sub, state, good = row.enabled(area), click = open)
}

internal class ActionState {
    var busy by mutableStateOf(false)
    var failure by mutableStateOf<Exception?>(null)
    var confirmation by mutableStateOf<Confirmation?>(null)
    var result by mutableStateOf<List<String>>(emptyList())
    var notice by mutableStateOf("")
    var remain by mutableStateOf(false)
    var revealedKey by mutableStateOf("")
    fun ask(label: String, message: String, destructive: Boolean = false, run: suspend () -> Unit) {
        if (busy) return
        remain = false
        confirmation = Confirmation(label, message, destructive, run)
    }
}

internal class Confirmation(val label: String, val message: String, val destructive: Boolean, val run: suspend () -> Unit)

@Composable private fun AdminEditor(service: Management, site: Site, user: Account, row: JSONObject?, close: (Boolean) -> Unit, model: String = "") {
    val area = service.area
    val action = remember(service, row) { ActionState() }
    ActionDialog(action) { close(true) }
    ScrollPage {
        if (row != null && area != OPTIONS && area != PRICES) Panel {
            Column(Modifier.padding(16.dp)) {
                Text(row.title(area), style = type.titleLarge)
                if (area == USERS) {
                    PairLine(str(R.string.balance), site.amount(row.optLong("quota")))
                    PairLine(str(R.string.spent), site.amount(row.optLong("used_quota")))
                }
                RecordDetails(area, row)
            }
        }
        when (area) {
            PRICES -> PriceForm(service, row, action)
            OPTIONS -> OptionForm(service, requireNotNull(row), action)
            OAUTH -> OAuthForm(service, row, action)
            else -> RecordForm(service, user, row, action, PREFILLS.allowed(site, user), model)
        }
    }
}

@Composable internal fun ActionDialog(action: ActionState, done: () -> Unit) {
    val scope = rememberCoroutineScope()
    BackHandler(action.busy) { }
    if (action.busy) AlertDialog(onDismissRequest = {}, text = { Loading() }, confirmButton = {})
    action.failure?.let { error ->
        AlertDialog(onDismissRequest = { action.failure = null }, text = { Failure(error) }, confirmButton = {
            TextButton(onClick = { action.failure = null }) { Text(str(R.string.close)) }
        })
    }
    if (action.revealedKey.isNotBlank()) {
        val clear = { action.revealedKey = "" }
        LaunchedEffect(action) { kotlinx.coroutines.delay(30_000); clear() }
        val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        DisposableEffect(owner, action) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) clear()
            }
            owner.lifecycle.addObserver(observer)
            onDispose { owner.lifecycle.removeObserver(observer); clear() }
        }
        AlertDialog(onDismissRequest = clear, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(str(R.string.key_revealed)) }, text = { Text(action.revealedKey, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = clear) { Text(str(R.string.close)) } })
    }
    if (action.result.isNotEmpty() || action.notice.isNotBlank()) {
        val close = { action.result = emptyList(); action.notice = ""; if (!action.remain) done() }
        AlertDialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(str(if (action.result.isNotEmpty()) R.string.codes else R.string.field_result)) },
            text = { androidx.compose.foundation.text.selection.SelectionContainer {
                Text(action.notice.ifBlank { action.result.joinToString("\n") }, Modifier.verticalScroll(rememberScrollState()))
            } }, confirmButton = { TextButton(onClick = close) { Text(str(R.string.close)) } })
    }
    action.confirmation?.let { confirm ->
        Confirm(confirm.label, confirm.message, confirm.label, { action.confirmation = null }, confirm.destructive) {
            action.confirmation = null
            if (!action.busy) {
                action.busy = true
                action.failure = null
                scope.launch {
                    try {
                        confirm.run()
                        if (action.result.isEmpty() && action.notice.isBlank() && !action.remain) done()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { action.failure = e }
                    finally { action.busy = false }
                }
            }
        }
    }
}

@Composable internal fun fieldLabel(key: String): String {
    val label = when (key) {
        "status" -> R.string.status; "user_id" -> R.string.user_id; "username" -> R.string.username; "role" -> R.string.permission_role
        "channel", "channel_id" -> R.string.channel_id; "token_name" -> R.string.key; "upstream_request_id" -> R.string.upstream_id
        "category" -> R.string.audit_category; "auth_method" -> R.string.auth_method; "event_id" -> R.string.event_id
        "ip" -> return "IP"; "user_agent" -> return "User-Agent"; "method" -> R.string.http_method
        "email" -> R.string.field_email; "response_time" -> R.string.latency; "request_count" -> R.string.requests
        "trade_no" -> R.string.field_trade; "money" -> R.string.field_money; "payment_method" -> R.string.field_payment
        "task_id" -> R.string.task_id; "model_name" -> R.string.model; "action" -> R.string.field_action; "route" -> R.string.field_route
        "request_id" -> R.string.field_request; "platform" -> R.string.field_platform; "progress" -> R.string.field_progress
        "hardware_info" -> R.string.field_hardware; "time_remaining" -> R.string.field_remaining; "runtime_status" -> R.string.field_runtime
        "plugin" -> R.string.plugins; "node_name" -> R.string.field_node; "type" -> R.string.field_type; "version" -> R.string.field_version
        "created_at" -> R.string.field_created; "updated_at" -> R.string.field_updated; "submit_time" -> R.string.field_submitted
        "last_seen_at" -> R.string.field_seen; "started_at" -> R.string.field_started; "description" -> R.string.description
        "name_rule" -> R.string.name_rule; "icon" -> R.string.icon_name; "tags" -> R.string.tags; "vendor" -> R.string.vendor
        "endpoints" -> R.string.endpoints; "result" -> R.string.field_result; "error" -> R.string.error; "group" -> R.string.group
        else -> return if (key == "id") "ID" else key
    }
    return str(label)
}

@Composable private fun RecordDetails(area: Area, row: JSONObject) {
    for (field in listOf("id", "status", "user_id", "username", "role", "email", "response_time", "request_count", "trade_no",
        "money", "payment_method", "task_id", "model_name", "action", "route", "request_id", "platform", "progress", "hardware_info",
        "time_remaining", "runtime_status", "plugin", "node_name", "type", "version", "created_at", "updated_at", "submit_time", "started_at", "last_seen_at")) {
        val raw = row.text(field)
        if (raw.isBlank() || raw == row.title(area)) continue
        val value = when {
            field in listOf("created_at", "updated_at", "submit_time", "started_at", "last_seen_at") && row.optLong(field) > 0 -> dateTime(row.optLong(field), "yyyy-MM-dd HH:mm")
            field == "status" && area in listOf(CHANNELS, MODELS, USERS, CODES) -> str(when {
                area == CODES && raw == "3" -> R.string.redeemed
                row.enabled(area) -> R.string.enabled
                else -> R.string.disabled
            })
            field == "type" && area == CHANNELS -> channelTypes[raw] ?: raw
            field == "role" -> str(when (raw) { "100" -> R.string.root_role; "10" -> R.string.staff_role; else -> R.string.ordinary_role })
            field == "response_time" -> "$raw ms"
            else -> raw
        }
        PairLine(fieldLabel(field), value)
    }
    if (area == AUDIT) {
        PairLine(str(R.string.field_result), str(if (row.optBoolean("success")) R.string.result_ok else R.string.result_failed))
        for (key in listOf("event_id", "category", "method", "auth_method", "ip", "user_agent")) {
            if (row.text(key).isNotEmpty()) PairLine(fieldLabel(key), row.text(key))
        }
    }
    if (area == JOBS && row.text("result").isNotBlank()) PairLine(str(R.string.field_result), row.text("result").take(1600))
}

@Composable internal fun AdminSections(site: Site, user: Account, open: (Area) -> Unit) {
    adminGroups.forEach { (title, sections) ->
        val visible = sections.filter { it.allowed(site, user) }
        if (visible.isNotEmpty()) {
            Section(str(title))
            Panel {
                visible.forEachIndexed { i, item ->
                    if (i > 0) Rule()
                    Box(Modifier.testTag("ADMIN_${item.name}")) { Entry(item.icon, str(item.label)) { open(item) } }
                }
            }
        }
    }
}
