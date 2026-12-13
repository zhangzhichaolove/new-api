package peak.chao.newapi.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import peak.chao.newapi.R
import peak.chao.newapi.data.*
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.*

internal val colors @Composable get() = MaterialTheme.colorScheme
internal val type @Composable get() = MaterialTheme.typography
internal val rounded = RoundedCornerShape(22.dp)
internal val fieldShape = RoundedCornerShape(16.dp)

@Composable internal fun SignalMark(modifier: Modifier) {
    Image(
        painter = painterResource(R.drawable.new_api_logo),
        contentDescription = null,
        // The official image has 96 px of transparent padding on each side.
        modifier = modifier.background(colors.surface, CircleShape).scale(1.28f),
    )
}

@Composable internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = rounded, color = colors.surface) { Column(content = content) }
}

@Composable internal fun ScrollPage(scroll: androidx.compose.foundation.ScrollState = rememberScrollState(), content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 20.dp).padding(bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
}

@Composable internal fun Header(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(start = if (back == null) 20.dp else 6.dp, end = 10.dp, top = 10.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, str(R.string.back)) }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = if (back == null) type.headlineLarge else type.headlineSmall)
        actions()
    }
}

@Composable internal fun Section(label: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).semantics { heading() }, style = type.titleLarge)
        action()
    }
}

@Composable internal fun Glyph(image: ImageVector, good: Boolean = false, warning: Boolean = false) {
    val bg = when { warning -> colors.errorContainer; good -> colors.secondaryContainer; else -> colors.primaryContainer }
    val fg = when { warning -> colors.onErrorContainer; good -> colors.onSecondaryContainer; else -> colors.primary }
    Box(Modifier.size(40.dp).background(bg, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Icon(image, null, Modifier.size(21.dp), tint = fg)
    }
}

@Composable internal fun Entry(image: ImageVector, title: String, sub: String = "", value: String? = null,
                                good: Boolean = false, warning: Boolean = false, click: (() -> Unit)? = null) {
    val target = if (click == null) Modifier else Modifier.clickable(role = Role.Button, onClick = click)
    Row(Modifier.fillMaxWidth().then(target).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(image, good, warning)
        Column(Modifier.weight(1f)) {
            Text(title, style = type.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub, style = type.bodySmall, color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (value != null) Text(value, Modifier.widthIn(max = 116.dp), style = type.labelLarge, color = if (warning) colors.error else colors.onSurface)
        else if (click != null) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = colors.onSurfaceVariant)
    }
}

@Composable internal fun Rule() = HorizontalDivider(Modifier.padding(start = 68.dp), thickness = .5.dp, color = colors.outlineVariant)

@Composable internal fun PairLine(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.weight(.43f), style = type.bodyMedium, color = colors.onSurfaceVariant)
        Text(value.ifBlank { "—" }, Modifier.weight(.57f), style = type.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable internal fun Primary(text: String, busy: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    Button(onClick = click, enabled = !busy && enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = fieldShape) {
        if (busy) Loading() else Text(text, style = type.titleMedium)
    }
}

@Composable internal fun Loading() {
    Box(Modifier.fillMaxWidth().padding(4.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
    }
}

@Composable internal fun Failure(error: Throwable, retry: (() -> Unit)? = null) {
    val id = when ((error as? ApiError)?.problem) {
        Problem.CONFLICT -> R.string.stale_record
        Problem.LOGIN -> R.string.login_error
        Problem.EXPIRED -> R.string.expired
        Problem.CHALLENGE -> R.string.challenge_error
        Problem.TLS -> R.string.tls_error
        Problem.NETWORK -> R.string.network_error
        Problem.PERMISSION -> R.string.permission_error
        Problem.RATE -> R.string.rate_error
        Problem.REDIRECT -> R.string.redirect_error
        Problem.REQUEST -> R.string.request_error
        Problem.STORAGE -> R.string.storage_error
        Problem.TOO_LARGE -> R.string.size_error
        else -> if (error is IOException) R.string.network_error else R.string.server_error
    }
    val detail = (error as? ApiError)?.detail.orEmpty()
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(detail.ifBlank { str(id) }, color = colors.error, style = type.bodyMedium)
        if (retry != null) TextButton(onClick = retry) { Text(str(R.string.retry)) }
    }
}

@Composable internal fun Empty(text: String = str(R.string.empty)) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = colors.onSurfaceVariant, style = type.bodyLarge)
    }
}

@Composable internal fun <T> Fetch(vararg keys: Any?, fetch: suspend () -> T, content: @Composable (T) -> Unit) {
    val result = remember(keys.toList()) { mutableStateOf<Result<T>?>(null) }
    FetchResult(result, fetch, content)
}

@Composable internal fun <T> FetchResult(result: MutableState<Result<T>?>, fetch: suspend () -> T, content: @Composable (T) -> Unit) {
    val loaded = result.value
    when {
        loaded == null -> {
            LaunchedEffect(result) {
                result.value = try { Result.success(fetch()) } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Result.failure(e) }
            }
            Box(Modifier.padding(24.dp)) { Loading() }
        }
        loaded.isFailure -> Box(Modifier.padding(16.dp)) { Failure(loaded.exceptionOrNull()!!) { result.value = null } }
        else -> content(loaded.getOrThrow())
    }
}

@Composable internal fun Confirm(title: String, description: String, action: String, dismiss: () -> Unit, destructive: Boolean = false, accept: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = { Text(description) },
        confirmButton = { TextButton(onClick = accept) { Text(action, color = if (destructive) colors.error else colors.primary) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(str(R.string.cancel)) } })
}

@Composable internal fun Choices(labels: List<String>, index: Int, modifier: Modifier = Modifier, select: (Int) -> Unit) {
    Row(modifier.clip(RoundedCornerShape(15.dp)).background(colors.surfaceVariant).padding(3.dp)) {
        labels.forEachIndexed { i, label ->
            val active = i == index
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                .background(if (active) colors.surface else Color.Transparent).semantics { selected = active }
                .clickable(role = Role.Tab) { select(i) }.padding(4.dp), contentAlignment = Alignment.Center) {
                Text(label, style = type.labelLarge, color = if (active) colors.primary else colors.onSurfaceVariant)
            }
        }
    }
}

internal fun dateTime(seconds: Long, pattern: String = "MM-dd HH:mm"): String = if (seconds <= 0) "—" else
    SimpleDateFormat(pattern, Locale.getDefault()).format(Date(seconds * 1000))
