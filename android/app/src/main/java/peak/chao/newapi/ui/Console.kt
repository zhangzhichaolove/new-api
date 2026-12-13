package peak.chao.newapi.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import peak.chao.newapi.ConsoleModel
import peak.chao.newapi.R
import peak.chao.newapi.data.*

internal enum class Screen(val label: Int, val icon: ImageVector, val list: CollectionKind? = null) {
    HOME(R.string.home, Icons.Rounded.SpaceDashboard), CHAT(R.string.chat, Icons.AutoMirrored.Rounded.Chat),
    KEYS(R.string.keys, Icons.Rounded.Key), LOGS(R.string.logs, Icons.AutoMirrored.Rounded.ReceiptLong),
    SETTINGS(R.string.settings, Icons.Rounded.Settings), TOPUPS(R.string.topups, Icons.Rounded.AccountBalanceWallet, CollectionKind.TOPUPS),
    SUBS(R.string.subscriptions, Icons.Rounded.Layers), SESSIONS(R.string.sessions, Icons.Rounded.Devices),
    AUDIT(R.string.audit, Icons.Rounded.Policy, CollectionKind.AUDIT), TASKS(R.string.tasks, Icons.Rounded.Checklist, CollectionKind.TASKS),
    MARKET(R.string.market, Icons.Rounded.Widgets), MONITOR(R.string.monitor, Icons.Rounded.MonitorHeart),
    ADMIN(R.string.admin, Icons.Rounded.AdminPanelSettings),
    NOTICE(R.string.notice, Icons.Rounded.Campaign)
}
private val tabs = listOf(Screen.HOME, Screen.CHAT, Screen.KEYS, Screen.SETTINGS)

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun Console(app: ConsoleModel, api: Gateway, site: Site, user: Account) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    val holder = rememberSaveableStateHolder()
    val tab = if (screen in tabs) screen else Screen.SETTINGS
    var parent by rememberSaveable { mutableStateOf(Screen.SETTINGS) }
    val back = { screen = if (screen in tabs) Screen.HOME else parent }
    val open = { next: Screen ->
        if (screen in tabs && next !in tabs) parent = screen
        screen = next
    }
    val allowed = when (screen) {
        Screen.MARKET -> site.navigation.visible("pricing", user)
        Screen.MONITOR -> site.navigation.visible("modelMonitor", user)
        Screen.ADMIN -> user.admin
        else -> true
    }
    if (!allowed) {
        LaunchedEffect(screen) { screen = Screen.SETTINGS }
        return
    }
    BackHandler(screen != Screen.HOME, onBack = back)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 680.dp
        Row(Modifier.fillMaxSize()) {
            if (wide) NavigationRail(containerColor = colors.surface, windowInsets = WindowInsets(0)) {
                Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    SignalMark(Modifier.padding(vertical = 22.dp).size(40.dp))
                    tabs.forEach { item -> NavigationRailItem(tab == item, { open(item) },
                        icon = { Icon(item.icon, null) }, label = { Text(str(item.label)) }, modifier = Modifier.testTag(item.name)) }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.weight(1f).widthIn(max = 820.dp).fillMaxWidth()) {
                    holder.SaveableStateProvider(screen.name) {
                        when (screen) {
                            Screen.HOME -> Dashboard(app, api, site, user, open)
                            Screen.CHAT -> Chat(app, api)
                            Screen.KEYS -> Keys(api, site)
                            Screen.LOGS -> Logs(api, site, user, back)
                            Screen.MARKET -> ModelMarket(api, site, back)
                            Screen.MONITOR -> ModelMonitor(api, site, back)
                            Screen.ADMIN -> AdminCenter(api, site, user, { app.refreshSettings(api) }, back)
                            Screen.SETTINGS -> Settings(app, api, site, user, open)
                            else -> Details(screen, api, site, back)
                        }
                    }
                }
                if (!wide && screen in tabs && !WindowInsets.isImeVisible) {
                    ConsoleTabs(tab, open)
                }
            }
        }
    }
}

@Composable private fun Settings(app: ConsoleModel, api: Gateway, site: Site, user: Account, open: (Screen) -> Unit) {
    var logout by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<Exception?>(null) }
    LaunchedEffect(api, revision) {
        failure = null
        try { app.refreshSettings(api) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e }
    }
    Header(str(R.string.settings)) {
        IconButton(onClick = { revision++ }) { Icon(Icons.Rounded.Refresh, str(R.string.refresh)) }
    }
    ScrollPage {
        failure?.let { Failure(it) { revision++ } }
        Panel {
            Entry(Icons.Rounded.AccountCircle, user.name, "@${user.username} · ID ${user.id}", user.group)
            Rule()
            Entry(Icons.Rounded.Dns, str(R.string.address), api.server.address, click = { app.edit(true) })
            Rule()
            Entry(Screen.NOTICE.icon, site.name, site.version, str(R.string.notice)) { open(Screen.NOTICE) }
        }
        SettingsFeatures(site, user, open)
        Section(str(R.string.wallet))
        Panel {
            Entry(Icons.Rounded.Payments, str(R.string.balance), site.amount(user.quota), good = true)
            Rule(); SettingsLink(Screen.TOPUPS, open)
            Rule(); SettingsLink(Screen.SUBS, open)
        }
        Section(str(R.string.security))
        Panel {
            if (!api.personal) { SettingsLink(Screen.SESSIONS, open); Rule() }
            SettingsLink(Screen.AUDIT, open); Rule(); SettingsLink(Screen.TASKS, open)
        }
        if (app.busy) Loading() else Button(onClick = { logout = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape = fieldShape, colors = ButtonDefaults.buttonColors(containerColor = colors.surface, contentColor = colors.error)) {
            Text(str(R.string.logout), style = type.titleMedium)
        }
    }
    if (logout) Confirm(str(R.string.logout), str(R.string.logout_body), str(R.string.logout), { logout = false }, true) {
        logout = false; app.logout()
    }
}

@Composable private fun SettingsLink(item: Screen, open: (Screen) -> Unit) {
    Box(Modifier.testTag(item.name)) { Entry(item.icon, str(item.label)) { open(item) } }
}

@Composable private fun Details(screen: Screen, api: Gateway, site: Site, back: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    Header(str(screen.label), back) { IconButton(onClick = { revision++ }) { Icon(Icons.Rounded.Refresh, str(R.string.refresh)) } }
    ScrollPage {
        if (screen.list != null) {
            Records(api, screen.list, revision) { record ->
                val status = record.optString("status")
                when (screen) {
                    Screen.AUDIT -> Entry(screen.icon, record.optString("action"), "${dateTime(record.optLong("created_at"))}  ·  ${record.optString("route")}",
                        status, warning = !record.optBoolean("success"))
                    Screen.TASKS -> Entry(screen.icon, record.optString("action"), "${dateTime(record.optLong("submit_time"))}  ·  ${record.optString("task_id")}", status)
                    Screen.TOPUPS -> Entry(screen.icon, record.optString("payment_method"), "${dateTime(record.optLong("create_time"))}  ·  $status", record.optString("money"))
                    else -> Unit
                }
            }
        } else Panel {
            when (screen) {
                Screen.NOTICE -> Fetch(revision, fetch = { api.notice() }) { value ->
                    if (value.isBlank()) Empty() else Text(value, Modifier.padding(20.dp))
                }
                Screen.SESSIONS -> Fetch(revision, fetch = { api.sessions() }) { data ->
                    if (data.isEmpty()) Empty()
                    data.forEachIndexed { i, row ->
                        if (i > 0) Rule()
                        Entry(screen.icon, if (row.optBoolean("current")) str(R.string.current) else row.optString("user_agent"),
                            "${row.optString("ip")} · ${dateTime(row.optLong("last_active_at"))}", good = row.optBoolean("current"))
                    }
                }
                Screen.SUBS -> Fetch(revision, fetch = { api.subscriptions() }) { data ->
                    if (data.isEmpty()) Empty()
                    data.forEachIndexed { i, row ->
                        val sub = row.optJSONObject("subscription") ?: return@forEachIndexed
                        if (i > 0) Rule()
                        Entry(screen.icon, "#${sub.optInt("plan_id")} · ${sub.optString("status")}",
                            "${str(R.string.expires)} ${dateTime(sub.optLong("end_time"), "yyyy-MM-dd")}", site.amount(sub.optLong("amount_used")))
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable internal fun ConsoleTabs(tab: Screen, open: (Screen) -> Unit) {
    NavigationBar(containerColor = colors.surface, windowInsets = WindowInsets(0), tonalElevation = 0.dp) {
        tabs.forEach { item ->
            NavigationBarItem(tab == item, { open(item) }, modifier = Modifier.testTag(item.name),
                icon = { Icon(item.icon, null) }, label = { Text(str(item.label), style = type.labelSmall) },
                colors = NavigationBarItemDefaults.colors(selectedIconColor = colors.primary, selectedTextColor = colors.primary,
                    indicatorColor = colors.primaryContainer, unselectedIconColor = colors.onSurfaceVariant, unselectedTextColor = colors.onSurfaceVariant))
        }
    }
}

@Composable internal fun SettingsFeatures(site: Site, user: Account, open: (Screen) -> Unit) {
    Section(str(R.string.activity_models))
    Panel {
        SettingsLink(Screen.LOGS, open)
        if (site.navigation.visible("pricing", user)) { Rule(); SettingsLink(Screen.MARKET, open) }
        if (site.navigation.visible("modelMonitor", user)) { Rule(); SettingsLink(Screen.MONITOR, open) }
    }
    if (user.admin && Area.entries.any { it.allowed(site, user) }) Panel { SettingsLink(Screen.ADMIN, open) }
}
