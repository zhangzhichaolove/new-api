package peak.chao.newapi.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as str
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import peak.chao.newapi.R
import peak.chao.newapi.BuildConfig
import peak.chao.newapi.ConsoleModel
import peak.chao.newapi.data.*

@Composable internal fun AppRoot(app: ConsoleModel) {
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), contentAlignment = Alignment.TopCenter) {
            val api = app.api
            val site = app.site
            val user = app.account
            when {
                app.editing -> Connection(app)
                site == null || api == null -> Column(Modifier.widthIn(max = 480.dp).fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    SignalMark(Modifier.size(68.dp))
                    Spacer(Modifier.height(32.dp))
                    val error = app.error
                    if (error == null) Loading() else {
                        Failure(error) { app.reconnect() }
                        TextButton(onClick = { app.edit(true) }) { Text(str(R.string.switch_server)) }
                    }
                }
                user == null -> key(api) { SignIn(app, api, site) }
                else -> key(api, user.id) { Console(app, api, site, user) }
            }
        }
    }
}

/** Three routes converge at the gateway. The form, not the artwork, is the focus on short screens. */
@Composable private fun ConnectionArt() {
    val line = colors.primary
    val mint = colors.secondary
    Box(Modifier.fillMaxWidth().height(158.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val center = Offset(w / 2, h / 2)
            drawCircle(Brush.radialGradient(listOf(line.copy(.14f), Color.Transparent), center, h * .54f), h * .54f, center)
            listOf(.36f, .48f).forEach { drawCircle(line.copy(.12f), h * it, center, style = Stroke(1.dp.toPx())) }
            for (side in listOf(-1, 1)) for (i in -1..1) {
                val x = center.x + side * w * (if (i == 0) .46f else .39f)
                val y = center.y + h * .29f * i
                val color = if (side * i == 1) mint else line
                val curve = Path().apply {
                    moveTo(x, y)
                    cubicTo(x - side * w * .19f, y, center.x + side * w * .26f, center.y, center.x, center.y)
                }
                drawPath(curve, color.copy(.34f), style = Stroke(1.6.dp.toPx()))
                val node = Offset(x, y)
                drawCircle(color.copy(.10f), 9.dp.toPx(), node)
                drawCircle(color.copy(.85f), 4.dp.toPx(), node)
            }
        }
        SignalMark(Modifier.size(74.dp))
    }
}

@Composable private fun Connection(app: ConsoleModel) {
    val old = app.api?.server
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var value by remember { mutableStateOf(old?.address.orEmpty()) }
    var invalid by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Boolean?>(null) }
    val candidate = Server.parse(value, BuildConfig.DEBUG)
    val switching = app.account != null && candidate != null && old?.address != candidate.address
    val permission = "android.permission.ACCESS_LOCAL_NETWORK"
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        if (granted && candidate != null) pending?.let { app.connect(candidate, it) }
        pending = null
    }
    fun submit(save: Boolean) {
        focus.clearFocus()
        if (candidate == null) { invalid = true; return }
        if (Build.VERSION.SDK_INT >= 37 && candidate.local && ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
            pending = save
            requestPermission.launch(permission)
        } else app.connect(candidate, save)
    }
    BackHandler(old != null) { app.edit(false) }
    Column(Modifier.widthIn(max = 530.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = 12.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (old != null) IconButton(onClick = { app.edit(false) }, enabled = !app.busy) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, str(R.string.back)) }
            Text(str(R.string.brand), style = type.titleLarge)
            Spacer(Modifier.weight(1f))
            Icon(Icons.Rounded.Dns, null, tint = colors.onSurfaceVariant)
        }
        ConnectionArt()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(str(if (old == null) R.string.connect else R.string.address), style = type.headlineLarge, modifier = Modifier.semantics { heading() })
            Text(str(if (old == null) R.string.connect_body else R.string.address_detail), style = type.bodyLarge, color = colors.onSurfaceVariant)
        }
        Panel {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value, {
                    value = it; invalid = false; denied = false; app.changed()
                }, Modifier.fillMaxWidth().testTag("server-url"), enabled = !app.busy && pending == null, singleLine = true,
                    isError = invalid, shape = fieldShape, label = { Text(str(R.string.address)) },
                    placeholder = { Text(str(R.string.address_hint)) },
                    leadingIcon = { Icon(Icons.Rounded.Language, null) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit(false) }))
                when {
                    invalid -> Text(str(R.string.invalid_address), style = type.bodyMedium, color = colors.error)
                    denied -> Text(str(R.string.local_permission), style = type.bodyMedium, color = colors.error)
                    app.error != null -> Failure(requireNotNull(app.error))
                    app.tested != null -> Text(str(R.string.connected, app.tested.orEmpty()), style = type.bodyMedium, color = colors.secondary, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    old == null -> Text(str(R.string.address_detail), style = type.bodyMedium, color = colors.onSurfaceVariant)
                }
                Primary(str(if (old == null) R.string.connect_save else R.string.save), app.busy, value.isNotBlank() && pending == null) {
                    if (switching) confirm = true else submit(true)
                }
            }
        }
        TextButton(onClick = { submit(false) }, enabled = !app.busy && value.isNotBlank() && pending == null, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Icon(Icons.Rounded.NetworkCheck, null); Spacer(Modifier.width(8.dp)); Text(str(R.string.test))
        }
    }
    if (confirm) Confirm(str(R.string.switch_server), str(R.string.switch_hint), str(R.string.continue_action), { confirm = false }) {
        confirm = false; submit(true)
    }
}

@Composable private fun SignIn(app: ConsoleModel, api: Gateway, site: Site) {
    val forced = site.turnstile || !site.passwordEnabled
    var pat by rememberSaveable { mutableStateOf(forced) }
    var name by rememberSaveable { mutableStateOf("") }
    var secret by remember(app.verifying, pat) { mutableStateOf("") }
    var show by remember(app.verifying, pat) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val ready = (pat || app.verifying || name.isNotBlank()) && secret.isNotEmpty()
    fun submit() {
        if (!ready || app.busy) return
        focus.clearFocus()
        app.signIn(name, secret, pat)
        secret = ""
    }
    BackHandler(app.verifying) { app.edit(false) }
    Column(Modifier.widthIn(max = 520.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 36.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)) {
        SignalMark(Modifier.size(60.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(str(if (app.verifying) R.string.twofa else R.string.welcome), style = type.headlineLarge)
            Text(site.name, style = type.titleMedium, color = colors.primary)
            Text(api.server.address, style = type.bodyMedium, color = colors.onSurfaceVariant)
        }
        Panel {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (!app.verifying && !forced) Choices(listOf(str(R.string.password_mode), str(R.string.pat_mode)), if (pat) 1 else 0) {
                    if (!app.busy) { pat = it == 1; app.changed() }
                }
                if (forced) Text(str(R.string.web_only), style = type.bodyMedium)
                if (pat) Text(str(R.string.pat_note), style = type.bodyMedium, color = colors.onSurfaceVariant)
                if (!pat && !app.verifying) OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().testTag("username"), enabled = !app.busy,
                    shape = fieldShape, singleLine = true, label = { Text(str(R.string.username)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth().testTag("secret"), enabled = !app.busy, singleLine = true,
                    shape = fieldShape, label = { Text(str(when { app.verifying -> R.string.code; pat -> R.string.pat; else -> R.string.password })) },
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }), trailingIcon = {
                        IconButton(onClick = { show = !show }) { Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, str(if (show) R.string.hide_password else R.string.show_password)) }
                    })
                app.error?.let { Failure(it) }
                if (app.signedOutOffline) Text(str(R.string.local_logout), color = colors.error)
                Primary(str(if (app.verifying) R.string.verify else R.string.login), app.busy, ready) { submit() }
            }
        }
        TextButton(onClick = { app.edit(!app.verifying) }, enabled = !app.busy, modifier = Modifier.align(Alignment.CenterHorizontally)) {
            Text(str(if (app.verifying) R.string.back else R.string.switch_server))
        }
    }
}
