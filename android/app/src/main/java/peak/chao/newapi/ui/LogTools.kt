package peak.chao.newapi.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as str
import kotlinx.coroutines.*
import org.json.JSONObject
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

@Composable internal fun LogTools(api: Gateway, site: Site, user: Account, all: Boolean, filters: Map<String, String>, revision: Int) {
    val canExport = site.logExport || user.admin
    Disclosure(str(if (canExport) R.string.log_tools else R.string.log_stats)) {
        if (filters.containsKey("request_id") || filters.containsKey("upstream_request_id")) {
            Text(str(R.string.log_record_filter), style = type.bodySmall)
        } else Fetch(filters, revision, fetch = {
            val route = if (all) "api/log/stat" else "api/log/self/stat"
            api.authorized(route, query = filters) { !all || Area.LOGS.allowed(site, it) }.getJSONObject("data")
        }) { stats ->
            PairLine(str(R.string.cost), site.amount(stats.optLong("quota")))
            PairLine("RPM · TPM", "${number(stats.optLong("rpm"))} · ${number(stats.optLong("tpm"))}")
        }
        if (canExport) key(api, filters, all, user.id) {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()
            var running by remember { mutableStateOf<Job?>(null) }
            var error by remember { mutableStateOf<Exception?>(null) }
            var saved by remember { mutableStateOf<Int?>(null) }
            val fileError = str(R.string.export_failed)
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
                if (uri != null && running == null) running = scope.launch {
                    try {
                        saved = context.saveLogExport(uri, api, site, all, filters)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = if (e is IOException || e is SecurityException) ApiError(Problem.STORAGE, fileError) else e }
                    finally { running = null }
                }
            }
            Text(if (site.logRangeDays > 0) str(R.string.export_range, site.logRangeDays) else str(R.string.export_privacy),
                style = type.bodySmall, color = colors.onSurfaceVariant)
            error?.let { Failure(it) }
            saved?.let { Text(str(R.string.export_done, it)) }
            if (running != null) ToolButton(str(R.string.cancel)) { running?.cancel() }
            else ToolButton(str(R.string.export_csv)) {
                saved = null
                error = null
                try { picker.launch("new-api-${if (all) "admin" else "self"}-${System.currentTimeMillis()}.csv") }
                catch (_: ActivityNotFoundException) { error = ApiError(Problem.STORAGE, fileError) }
            }
        }
    }
}

private suspend fun Context.saveLogExport(uri: Uri, api: Gateway, site: Site, all: Boolean, filters: Map<String, String>) = withContext(Dispatchers.IO) {
    if (uri.scheme != "content") throw IOException()
    val headers = buildList {
        add(R.string.time); add(R.string.field_type)
        if (all) add(R.string.username)
        add(R.string.key); add(R.string.group); add(R.string.model)
        if (all) add(R.string.channels)
        add(R.string.stream_test); add(R.string.input); add(R.string.output)
        add(R.string.export_cache_read); add(R.string.export_cache_write); add(R.string.cost); add(R.string.export_duration)
        add(R.string.ip_address); add(R.string.field_request); add(R.string.log_details)
    }.map { getString(it) }
    // Unlink the private working file immediately. No log data outlives its open descriptor on cancellation or process death.
    val temp = File.createTempFile("logs", ".csv", cacheDir)
    RandomAccessFile(temp, "rw").use { stage ->
        if (!temp.delete()) throw IOException()
        stage.write(("\uFEFF" + csvLine(headers)).toByteArray())
        val count = api.exportLogs(site, all, filters) { row ->
            ensureActive()
            val kind = row.optInt("type")
            stage.write(csvLine(row.exportCells(site, all, getString(logKindLabel(kind)))).toByteArray())
        }
        ensureActive()
        stage.seek(0)
        val output = contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
        output.use {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                ensureActive()
                val size = stage.read(buffer)
                if (size < 0) break
                it.write(buffer, 0, size)
            }
        }
        count
    }
}

internal fun JSONObject.exportCells(site: Site, all: Boolean, label: String) = buildList {
    val row = this@exportCells
    val kind = row.optInt("type")
    add(dateTime(row.optLong("created_at"), "yyyy-MM-dd HH:mm:ss")); add(label)
    if (all) add(row.text("username"))
    add(row.text("token_name")); add(row.text("group")); add(row.text("model_name"))
    if (all) add(if (row.optLong("channel") > 0) "#${row.text("channel")} ${row.text("channel_name")}".trimEnd() else "")
    if (kind in listOf(0, 2, 5, 6)) {
        val other = row.config("other")
        val split = (other?.optLong("cache_creation_tokens_5m") ?: 0) + (other?.optLong("cache_creation_tokens_1h") ?: 0)
        add(row.optBoolean("is_stream").toString()); add(row.optLong("prompt_tokens").toString()); add(row.optLong("completion_tokens").toString())
        add((other?.optLong("cache_tokens") ?: 0).toString()); add((if (split > 0) split else other?.optLong("cache_creation_tokens") ?: 0).toString())
        add(site.amount(row.optLong("quota")))
    } else repeat(6) { add("") }
    add(if (kind == 2 || kind == 5) row.optLong("use_time").toString() else "")
    add(row.text("ip")); add(row.text("request_id")); add(logDescription(row.text("content")))
}
