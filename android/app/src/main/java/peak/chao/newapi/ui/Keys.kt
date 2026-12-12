package peak.chao.newapi.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*

@Composable internal fun Keys(api: Gateway, site: Site) {
    var revision by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    var creating by remember { mutableStateOf(false) }
    Header(str(R.string.keys)) {
        IconButton(onClick = { revision++ }) { Icon(Icons.Rounded.Refresh, str(R.string.refresh)) }
        FilledIconButton(onClick = { creating = true }) { Icon(Icons.Rounded.Add, str(R.string.new_key)) }
    }
    ScrollPage {
        SearchField(str(R.string.key_search), query) { query = it }
        val filters = if (query.isBlank()) emptyMap() else mapOf("keyword" to query)
        Records(api, CollectionKind.KEYS, revision, filters) { token ->
            val status = token.optInt("status")
            val state = str(when (status) { 1 -> R.string.enabled; 3 -> R.string.expired_key; 4 -> R.string.exhausted; else -> R.string.disabled })
            val key = token.optString("key")
            val masked = if (key.length >= 6) "sk-••••${key.takeLast(4)}" else "••••"
            val remaining = if (token.optBoolean("unlimited_quota")) str(R.string.unlimited) else site.amount(token.optLong("remain_quota"))
            Entry(Icons.Rounded.Key, token.optString("name").ifBlank { "#${token.optInt("id")}" }, "$masked · $remaining", state, good = status == 1) {
                selected = token
            }
        }
    }
    if (creating || selected != null) KeyDialog(api, site, selected) { changed ->
        creating = false; selected = null
        if (changed) { revision++; query = "" }
    }
}

@Composable private fun KeyDialog(api: Gateway, site: Site, token: JSONObject?, close: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var quota by remember { mutableStateOf("") }
    var unlimited by remember { mutableStateOf(false) }
    var period by remember { mutableIntStateOf(1) }
    var action by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Exception?>(null) }
    val id = token?.optLong("id") ?: 0
    val enabled = token?.optInt("status") == 1
    val limit = quota.toLongOrNull()?.takeIf { it > 0 }
    val canCreate = name.isNotBlank() && name.trim().toByteArray().size <= 50 && (unlimited || limit != null)
    fun apply() {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try {
                when {
                    token == null -> {
                        val days = listOf(7, 30, -1)[period]
                        val expiry = if (days < 0) -1L else System.currentTimeMillis() / 1000 + days * 86400L
                        api.createKey(name.trim(), if (unlimited) null else requireNotNull(limit), expiry)
                    }
                    action == R.string.copy_key -> {
                        val full = api.fullKey(id)
                        val clip = ClipData.newPlainText("API key", full)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                        if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                    }
                    action == R.string.delete -> api.deleteKey(id)
                    else -> api.setKeyStatus(id, !enabled)
                }
                close(action != R.string.copy_key)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e }
            finally { busy = false }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) close(false) }, title = {
        Text(when {
            token == null -> str(R.string.new_key)
            action == R.string.delete -> str(R.string.delete_key)
            action == R.string.copy_key -> str(R.string.copy_key)
            else -> token.optString("name")
        })
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                token == null -> {
                    OutlinedTextField(name, { if (it.toByteArray().size <= 50) name = it }, Modifier.fillMaxWidth(), enabled = !busy,
                        singleLine = true, label = { Text(str(R.string.key_name)) }, shape = fieldShape)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(str(R.string.unlimited), Modifier.weight(1f)); Switch(unlimited, { unlimited = it }, enabled = !busy)
                    }
                    if (!unlimited) {
                        OutlinedTextField(quota, { if (it.length <= 18 && it.all(Char::isDigit)) quota = it }, Modifier.fillMaxWidth(),
                            enabled = !busy, singleLine = true, label = { Text(str(R.string.key_limit)) }, shape = fieldShape,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Text(if (limit == null) str(R.string.key_limit_hint) else site.amount(limit), style = type.bodySmall)
                    }
                    Text(str(R.string.valid_for), style = type.titleMedium)
                    Choices(listOf(pluralStringResource(R.plurals.days, 7, 7), pluralStringResource(R.plurals.days, 30, 30), str(R.string.never)), period) { if (!busy) period = it }
                }
                action == R.string.delete -> Text(str(R.string.delete_hint, token.optString("name")))
                action == R.string.copy_key -> Text(str(R.string.copy_notice))
                else -> {
                    val expires = token.optLong("expired_time")
                    PairLine(str(R.string.used), site.amount(token.optLong("used_quota")))
                    PairLine(str(R.string.remaining), if (token.optBoolean("unlimited_quota")) str(R.string.unlimited) else site.amount(token.optLong("remain_quota")))
                    PairLine(str(R.string.expires), if (expires < 1) str(R.string.never) else dateTime(expires, "yyyy-MM-dd"))
                    Primary(str(R.string.copy_key), enabled = !busy) { action = R.string.copy_key; error = null }
                    OutlinedButton(onClick = { apply() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(str(if (enabled) R.string.disable else R.string.enable)) }
                    TextButton(onClick = { action = R.string.delete; error = null }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(str(R.string.delete), color = colors.error)
                    }
                }
            }
            error?.let { Failure(it) }
            if (busy) Loading()
        }
    }, confirmButton = {
        if (token == null || action != 0) TextButton(onClick = { apply() }, enabled = !busy && (token != null || canCreate)) {
            Text(str(if (token == null) R.string.create else action), color = if (action == R.string.delete) colors.error else androidx.compose.ui.graphics.Color.Unspecified)
        }
    }, dismissButton = { TextButton(onClick = { close(false) }, enabled = !busy) { Text(str(R.string.cancel)) } })
}
