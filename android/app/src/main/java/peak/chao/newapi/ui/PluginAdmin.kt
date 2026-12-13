package peak.chao.newapi.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as str
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

@Composable internal fun PluginImport(service: Management, action: ActionState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf("") }
    var digest by remember { mutableStateOf("") }
    var remark by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            reading = true
            source = ""
            try {
                val (program, hash) = withContext(Dispatchers.IO) {
                    require(uri.scheme == "content")
                    val buffer = ByteArrayOutputStream()
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        val chunk = ByteArray(8192)
                        while (true) {
                            ensureActive()
                            val count = input.read(chunk)
                            if (count < 0) break
                            if (buffer.size() + count > SOURCE_LIMIT) throw ApiError(Problem.TOO_LARGE)
                            buffer.write(chunk, 0, count)
                        }
                    }
                    val bytes = buffer.toByteArray()
                    val code = bytes.decodeToString(throwOnInvalidSequence = true)
                    require(code.isNotBlank() && '\u0000' !in code)
                    code to MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                }
                source = program
                digest = hash
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { action.failure = e as? ApiError ?: ApiError(Problem.REQUEST) }
            finally { reading = false }
        }
    }
    FormPanel {
        Text(str(R.string.plugin_import_note), style = type.bodyMedium)
        ToolButton(str(R.string.plugin_file), enabled = !reading) {
            try { file.launch(arrayOf("application/javascript", "text/*", "application/octet-stream")) }
            catch (_: ActivityNotFoundException) { action.failure = ApiError(Problem.STORAGE) }
        }
        if (reading) Loading()
        if (source.isNotBlank()) {
            Text("SHA-256 · $digest", style = type.bodySmall)
            Text(source.take(1800), style = type.bodySmall, maxLines = 18, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            FormInput(str(R.string.remark), remark, "plugin_remark") { remark = it }
            val title = str(R.string.plugin_install)
            val issuesLabel = str(R.string.pricing_issues)
            val message = str(R.string.plugin_confirm, digest)
            Primary(title, action.busy) {
                action.ask(title, message, true) {
                    val result = service.installSource(source, remark)
                    val meta = result.getJSONObject("meta")
                    val issues = result.optJSONArray("pricing_issues").objects().map { it.text("model_name") }
                    action.notice = "${meta.text("name")} · ${meta.text("version")}" + if (issues.isEmpty()) "" else
                        "\n$issuesLabel: ${issues.joinToString()}"
                }
            }
        }
    }
}

@Composable internal fun PluginStore(service: Management, action: ActionState) {
    Disclosure(str(R.string.plugin_sources)) {
        Fetch(service, action, fetch = { service.sources() }) { initial ->
            val items = remember(initial) { initial.toMutableStateList() }
            for (source in items) {
                PairLine(source.name, source.index)
                ToolButton(str(R.string.delete), true) { items.remove(source) }
            }
            var name by remember { mutableStateOf("") }
            var index by remember { mutableStateOf("") }
            FormInput(str(R.string.name), name, "source_name") { name = it }
            FormInput(str(R.string.plugin_index), index, "source_url", invalid = index.isNotBlank() && !validHttpsEndpoint(index)) { index = it }
            ToolButton(str(R.string.create), enabled = name.isNotBlank() && validHttpsEndpoint(index) && items.none { it.index == index }) {
                items.add(PluginSource(name.trim(), index)); name = ""; index = ""
            }
            val save = str(R.string.save)
            val message = str(R.string.confirm_option, str(R.string.plugin_sources))
            Primary(save, action.busy, initial != items && name.isBlank() && index.isBlank()) {
                val next = items.toList()
                action.ask(save, message, true) { service.updateSources(initial, next) }
            }
        }
    }
    Disclosure(str(R.string.field_runtime)) {
        Fetch(service, action, fetch = { service.call("api/plugin/task/runtime/status").getJSONObject("data") }) { status ->
            PairLine(str(R.string.field_version), status.text("current_generation"))
            PairLine(str(R.string.field_updated), dateTime(status.optLong("generation_published_at")))
            PairLine(str(R.string.error), status.text("plugin_errors").ifBlank { "—" })
        }
    }
}

@Composable internal fun PluginPreview(service: Management, row: JSONObject, action: ActionState) {
    Disclosure(str(R.string.plugin_source)) {
        Fetch(row, fetch = {
            val key = safeSegment(row.getJSONObject("meta").getString("key"))
            service.call("${service.area.route}/$key").getJSONObject("data").getString("source")
        }) { code ->
            val pages = (code.length + 3999) / 4000
            var page by remember { mutableIntStateOf(0) }
            if (pages > 1) Picker(str(R.string.plugin_part), page.toString(), (0 until pages).associate { "$it" to "${it + 1} / $pages" }) { page = it.toInt() }
            Text(code.drop(page * 4000).take(4000), style = type.bodySmall)
        }
    }
    Disclosure(str(R.string.dry_run)) {
        var hook by remember { mutableStateOf("buildSubmitRequest") }
        var args by remember { mutableStateOf("[{}]") }
        Picker(str(R.string.plugin_hook), hook, pluginHooks.associateWith { it }) { hook = it }
        val valid = args.trimStart().startsWith('[') && validDocument(args)
        FormInput(str(R.string.plugin_args), args, "plugin_args", multiline = true, invalid = !valid) { args = it }
        val title = str(R.string.dry_run)
        val message = str(R.string.confirm_action, title, hook)
        ToolButton(title, enabled = valid) {
            action.ask(title, message) { action.notice = service.tryPlugin(row, hook, JSONArray(args)).take(32000); action.remain = true }
        }
    }
}

@Composable internal fun ProcessingPreview(service: Management, action: ActionState) {
    Disclosure(str(R.string.dry_run)) {
        var format by remember { mutableStateOf("openai") }
        var model by remember { mutableStateOf("") }
        var channel by remember { mutableStateOf("") }
        var group by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("{}") }
        var reply by remember { mutableStateOf("") }
        Text(str(R.string.dry_info), style = type.bodyMedium)
        Picker(str(R.string.field_type), format, mapOf("openai" to "OpenAI Chat", "openai_responses" to "OpenAI Responses",
            "claude" to "Claude", "gemini" to "Gemini")) { format = it }
        FormInput(str(R.string.model), model, "probe_model") { model = it }
        FormInput(str(R.string.group), group, "probe_group") { group = it }
        val invalidId = channel.isNotBlank() && (channel.toLongOrNull() ?: 0) <= 0
        FormInput(str(R.string.channel_id), channel, "probe_channel", number = true, invalid = invalidId) { channel = it }
        val valid = body.trimStart().startsWith('{') && validDocument(body)
        FormInput(str(R.string.dry_body), body, "probe_body", multiline = true, invalid = !valid) { body = it }
        FormInput(str(R.string.dry_reply), reply, "probe_reply", multiline = true) { reply = it }
        val title = str(R.string.dry_run)
        val message = str(R.string.confirm_action, title, model)
        ToolButton(title, enabled = !invalidId && valid && model.isNotBlank()) {
            action.ask(title, message) {
                val result = service.tryProcessing(format, model.trim(), group.trim(), channel.toLongOrNull(), JSONObject(body), reply)
                action.notice = result.toString(2).take(32000)
                action.remain = true
            }
        }
    }
}
