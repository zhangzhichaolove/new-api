package peak.chao.newapi.ui

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource as str
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import peak.chao.newapi.data.Area.*

@Composable internal fun AdminFilters(area: Area, applied: Map<String, String>, apply: (Map<String, String>) -> Unit) {
    val keys = area.filterKeys()
    if (keys.isEmpty()) return
    val title = str(R.string.admin_filters) + if (applied.isEmpty()) "" else " · ${applied.size}"
    Disclosure(title) {
        val draft = remember(applied) { mutableStateMapOf<String, String>().apply { putAll(applied) } }
        val all = mapOf("" to str(R.string.all))
        var valid = true
        if ("start_timestamp" in keys) {
            val range = (draft["end_timestamp"]?.toLongOrNull() ?: 0) - (draft["start_timestamp"]?.toLongOrNull() ?: 0)
            val days = if (range == 0L) "" else (range / 86400).toString()
            Picker(str(R.string.filter_days), days, all + mapOf("1" to str(R.string.last_day), "7" to str(R.string.usage), "30" to str(R.string.last_month))) {
                val end = System.currentTimeMillis() / 1000
                draft["end_timestamp"] = if (it.isBlank()) "" else end.toString()
                draft["start_timestamp"] = if (it.isBlank()) "" else (end - it.toLong() * 86400).toString()
            }
        }
        for (key in keys) {
            if (key.endsWith("_timestamp")) continue
            val value = draft[key].orEmpty()
            val label = when (key) {
                "model" -> str(R.string.model); "sort_order" -> str(R.string.sort_order); "sort_by" -> str(R.string.sort_field)
                "sync_official" -> str(R.string.sync_official); "square_state" -> str(R.string.square_state)
                "include_channel_models" -> str(R.string.include_channels); "success" -> str(R.string.field_result)
                else -> fieldLabel(key)
            }
            val options = when (key) {
                "type" -> if (area == CHANNELS) channelTypes else mapOf("1" to str(R.string.topup), "2" to str(R.string.consume),
                    "3" to str(R.string.management), "4" to str(R.string.system), "5" to str(R.string.error), "6" to str(R.string.refund), "7" to str(R.string.login))
                "role" -> mapOf("1" to str(R.string.ordinary_role), "10" to str(R.string.staff_role), "100" to str(R.string.root_role))
                "status", "sync_official" -> if (area == TASKS) null else mapOf("1" to str(R.string.enabled), (if (area == USERS) "2" else "0") to str(R.string.disabled))
                "square_state" -> mapOf("visible" to str(R.string.square_visible), "hidden" to str(R.string.square_hidden),
                    "partial" to str(R.string.square_partial), "unavailable" to str(R.string.square_unavailable))
                "category" -> mapOf("login" to str(R.string.login), "security" to str(R.string.nav_security), "operation" to str(R.string.management), "access_token" to str(R.string.keys))
                "success" -> mapOf("true" to str(R.string.result_ok), "false" to str(R.string.result_failed))
                "sort_order" -> mapOf("asc" to str(R.string.ascending), "desc" to str(R.string.descending))
                "sort_by" -> if (area == CHANNELS) mapOf("id" to "ID", "name" to str(R.string.name), "priority" to str(R.string.priority),
                    "balance" to str(R.string.balance), "response_time" to str(R.string.latency), "test_time" to str(R.string.last_test))
                else mapOf("id" to "ID", "username" to str(R.string.username), "quota" to str(R.string.balance), "group" to str(R.string.group),
                    "created_at" to str(R.string.field_created), "last_login_at" to str(R.string.last_login))
                else -> null
            }
            if (options != null) Picker(label, value, all + options) { draft[key] = it }
            else if (key == "include_channel_models") ToggleLine(label, value == "true") { draft[key] = if (it) "true" else "" }
            else {
                val numeric = key in listOf("channel_id", "channel")
                val invalid = numeric && value.isNotBlank() && (value.toIntOrNull() ?: 0) <= 0
                if (invalid) valid = false
                FormInput(label, value, "filter_$key", number = numeric, invalid = invalid) { draft[key] = it }
            }
        }
        Primary(str(R.string.filter_apply), false, valid) { apply(draft.mapValues { it.value.trim() }.filterValues(String::isNotBlank)) }
        ToolButton(str(R.string.clear_filters)) { draft.clear(); apply(emptyMap()) }
    }
}
