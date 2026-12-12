package peak.chao.newapi.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import peak.chao.newapi.ConsoleModel
import peak.chao.newapi.R
import peak.chao.newapi.data.Gateway

@Composable internal fun Chat(app: ConsoleModel, api: Gateway) {
    val chat = app.chat
    var confirm by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val state = rememberLazyListState()
    Header(str(R.string.chat)) {
        IconButton(onClick = { confirm = true }, enabled = chat.messages.isNotEmpty() || chat.draft.isNotEmpty()) {
            Icon(Icons.Rounded.EditNote, str(R.string.new_chat))
        }
    }
    if (api.personal) { Empty(str(R.string.chat_pat)); return }
    Column(Modifier.fillMaxSize().padding(horizontal = 18.dp).padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Fetch(api, fetch = { api.models() }) { models ->
            LaunchedEffect(models) {
                if (chat.model !in models) {
                    chat.model = if (chat.messages.isEmpty()) models.firstOrNull().orEmpty() else ""
                }
            }
            if (models.isEmpty()) Empty(str(R.string.no_models)) else {
                Panel { Entry(Icons.Rounded.Layers, chat.model.ifEmpty { str(R.string.choose_model) }) { if (!chat.sending) choosing = true } }
                if (choosing) ModelPicker(models, chat.model, { choosing = false }) { chat.model = it; choosing = false }
            }
        }
        if (chat.messages.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            SignalMark(Modifier.size(52.dp))
            Spacer(Modifier.height(16.dp))
            Text(str(R.string.chat_title), style = type.headlineSmall, textAlign = TextAlign.Center)
            Text(str(R.string.chat_hint), Modifier.padding(horizontal = 18.dp, vertical = 8.dp), style = type.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
        } else {
            LaunchedEffect(chat.messages.size, chat.sending) {
                if (chat.messages.isNotEmpty()) state.scrollToItem(chat.messages.lastIndex)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state, verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
                items(chat.messages) { msg ->
                    val mine = msg.role == "user"
                    Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                        Surface(modifier = Modifier.fillMaxWidth(if (mine) .84f else .94f), shape = fieldShape,
                            color = if (mine) colors.primaryContainer else colors.surface) {
                            Column(Modifier.padding(14.dp)) {
                                Text(if (mine) str(R.string.me) else msg.model, style = type.labelLarge, color = colors.primary)
                                Spacer(Modifier.height(5.dp))
                                SelectionContainer { Text(msg.content, style = type.bodyLarge) }
                            }
                        }
                    }
                }
            }
        }
        chat.error?.let { Failure(it) }
        if (chat.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(chat.draft, { chat.draft = it }, Modifier.weight(1f).testTag("message"), maxLines = 5, enabled = !chat.sending,
                placeholder = { Text(str(R.string.chat_input)) }, shape = rounded,
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface, focusedContainerColor = colors.surface))
            FilledIconButton(modifier = Modifier.size(50.dp), enabled = chat.sending || (chat.draft.isNotBlank() && chat.model.isNotEmpty()),
                onClick = {
                    focus.clearFocus()
                    if (chat.sending) chat.job?.cancel() else app.send(chat.draft.trim())
                }) { Icon(if (chat.sending) Icons.Rounded.Stop else Icons.Rounded.ArrowUpward, str(if (chat.sending) R.string.stop else R.string.send)) }
        }
    }
    if (confirm) Confirm(str(R.string.clear_chat), str(R.string.clear_chat_hint), str(R.string.new_chat), { confirm = false }) {
        val current = chat.model
        chat.clear(); chat.model = current; confirm = false
    }
}

@Composable private fun ModelPicker(models: List<String>, current: String, dismiss: () -> Unit, select: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    val matches = remember(models, search) { models.filter { it.contains(search.trim(), ignoreCase = true) } }
    AlertDialog(onDismissRequest = dismiss, title = { Text(str(R.string.choose_model)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), shape = fieldShape, singleLine = true, placeholder = { Text(str(R.string.search_models)) })
            if (matches.isEmpty()) Empty(str(R.string.no_matches))
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(matches, key = { it }) { name ->
                    TextButton(onClick = { select(name) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(name, Modifier.weight(1f), color = if (name == current) colors.primary else colors.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        if (name == current) Icon(Icons.Rounded.Check, null)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(str(R.string.close)) } })
}
