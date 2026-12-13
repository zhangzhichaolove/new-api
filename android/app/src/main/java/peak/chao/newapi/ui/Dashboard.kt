package peak.chao.newapi.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import peak.chao.newapi.ConsoleModel
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import java.util.Calendar

@Composable internal fun Dashboard(app: ConsoleModel, api: Gateway, site: Site, user: Account, open: (Screen) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf<Exception?>(null) }
    LaunchedEffect(revision) {
        failed = null
        try { app.updateAccount(api, api.account()) } catch (e: CancellationException) { throw e } catch (e: Exception) { failed = e }
    }
    Header(str(R.string.home)) {
        IconButton(onClick = { revision++ }) { Icon(Icons.Rounded.Refresh, str(R.string.refresh)) }
        IconButton(onClick = { open(Screen.SETTINGS) }) {
            Box(Modifier.size(38.dp).background(colors.primaryContainer, CircleShape).semantics { contentDescription = user.name }, contentAlignment = Alignment.Center) {
                Text(user.name.take(1).uppercase(), style = type.titleMedium, color = colors.primary)
            }
        }
    }
    ScrollPage {
        failed?.let { Failure(it) { revision++ } }
        Panel {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AccountBalanceWallet, null, tint = colors.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(str(R.string.balance), style = type.bodyMedium, color = colors.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Text(site.name, Modifier.weight(1f), style = type.labelLarge, color = colors.primary, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
                Text(site.amount(user.quota), style = type.headlineLarge)
                Spacer(Modifier.height(2.dp))
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(str(R.string.spent), style = type.bodySmall, color = colors.onSurfaceVariant)
                        Text(site.amount(user.used), style = type.titleMedium)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(str(R.string.total_requests), style = type.bodySmall, color = colors.onSurfaceVariant)
                        Text(number(user.requests), style = type.titleMedium)
                    }
                }
            }
        }
        val days = remember(revision) { recentDays() }
        Fetch(revision, fetch = { api.usage(days.first(), System.currentTimeMillis() / 1000) }) { usage ->
            Panel { UsageChart(site, days, usage) }
            val ranked = remember(usage) {
                usage.groupBy { it.optString("model_name") }.filterKeys { it.isNotBlank() }
                    .mapValues { (_, rows) -> rows.sumOf { it.optLong("count") } }.entries.sortedByDescending { it.value }.take(3)
            }
            if (ranked.isNotEmpty()) {
                Section(str(R.string.popular))
                Panel {
                    ranked.forEachIndexed { index, model ->
                        if (index > 0) Rule()
                        Entry(Icons.Rounded.Layers, model.key, value = number(model.value))
                    }
                }
            }
        }
        Section(str(R.string.recent)) { TextButton(onClick = { open(Screen.LOGS) }) { Text(str(R.string.view_all)) } }
        Panel {
            Fetch(revision, fetch = { api.page(CollectionKind.LOGS, 1, size = 4) }) { result ->
                if (result.items.isEmpty()) Empty()
                result.items.forEachIndexed { i, item ->
                    if (i > 0) Rule()
                    LogRow(site, item)
                }
            }
        }
    }
}

@Composable internal fun UsageChart(site: Site, days: List<Long>, usage: List<JSONObject>) {
    var metric by rememberSaveable { mutableIntStateOf(0) }
    var selectedDay by rememberSaveable { mutableIntStateOf(-1) }
    val bars = remember(usage, metric) {
        val field = listOf("count", "token_used", "quota")[metric]
        val totals = LongArray(7)
        usage.forEach { row ->
            val index = days.indexOfLast { it <= row.optLong("created_at") }
            if (index >= 0) totals[index] += row.optLong(field)
        }
        totals
    }
    val max = bars.maxOrNull()?.coerceAtLeast(1) ?: 1L
    val value = if (selectedDay == -1) bars.sum() else bars[selectedDay]
    val names = listOf(str(R.string.requests), str(R.string.tokens), str(R.string.cost))
    Column(Modifier.padding(horizontal = 16.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (selectedDay < 0) str(R.string.usage) else dateTime(days[selectedDay], "MM/dd"), Modifier.weight(1f), style = type.titleMedium)
            Text(if (metric == 2) site.amount(value) else number(value), style = type.titleLarge, color = colors.primary)
        }
        Choices(names, metric) { metric = it }
        Row(Modifier.fillMaxWidth()) {
            bars.forEachIndexed { i, count ->
                val active = i == selectedDay
                val label = dateTime(days[i], "M/d")
                val spoken = "$label · ${names[metric]} ${if (metric == 2) site.amount(count) else number(count)}"
                Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).semantics { contentDescription = spoken; selected = active }
                    .clickable { selectedDay = if (active) -1 else i }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth(.54f).height(110.dp).clip(RoundedCornerShape(8.dp)).background(colors.surfaceVariant), contentAlignment = Alignment.BottomCenter) {
                        if (count > 0) Box(Modifier.fillMaxWidth().fillMaxHeight((count.toFloat() / max).coerceIn(.025f, 1f))
                            .background(if (active || selectedDay < 0) colors.primary else colors.primary.copy(alpha = .38f), RoundedCornerShape(8.dp)))
                    }
                    Spacer(Modifier.height(7.dp))
                    Text(label, style = type.labelSmall, color = if (active) colors.primary else colors.onSurfaceVariant,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

internal fun recentDays(): List<Long> {
    val calendar = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DATE, -6)
    }
    return List(7) { (calendar.timeInMillis / 1000).also { calendar.add(Calendar.DATE, 1) } }
}
