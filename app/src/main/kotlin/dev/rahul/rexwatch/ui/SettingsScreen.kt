@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.rahul.rexwatch.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.Settings

/** Plain HTTP would put everything typed in the clear, so only this phone itself may use it. */
fun serverIsValid(raw: String): Boolean {
    val url = Settings.normalise(raw)
    val host = url.substringAfter("://").substringBefore('/')
    return url.startsWith("https://") && '.' in host && !host.startsWith('.') && !host.endsWith('.') || url.startsWith("http://127.0.0.1")
}

@Composable
fun SettingsScreen(app: App, first: Boolean, onDone: () -> Unit) {
    var server by remember { mutableStateOf(app.settings.server) }
    var roots by remember { mutableStateOf(app.settings.roots) }
    val watching by app.watching.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    val licence = remember { context.resources.openRawResource(R.raw.ofl).bufferedReader().use { it.readText() } }
    SettingsContent(
        server = server, roots = roots, first = first, version = version, licence = licence, watching = watching,
        onWatch = rememberWatchToggle(app),
        onServer = { raw -> val url = Settings.normalise(raw); server = url; app.connectTo(url); if (first) onDone() },
        onRoots = { roots = it; app.settings.roots = it },
        onBack = onDone,
    )
}

/** Turning alerts on asks for notifications, then to be left running with the screen off. */
@SuppressLint("BatteryLife") // Alerts must arrive with the screen off, which is the whole point of them.
@Composable
private fun rememberWatchToggle(app: App): (Boolean) -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) return@rememberLauncherForActivityResult
        app.setAlerts(true)
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isIgnoringBatteryOptimizations(context.packageName)) {
            context.startActivity(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()))
        }
    }
    return { want -> if (want) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else app.setAlerts(false) }
}

@Composable
fun SettingsContent(
    server: String,
    roots: List<String>,
    first: Boolean,
    version: String,
    licence: String = "",
    watching: Boolean = false,
    onWatch: (Boolean) -> Unit = {},
    onServer: (String) -> Unit = {},
    onRoots: (List<String>) -> Unit = {},
    onBack: () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var editing by remember { mutableStateOf<String?>(null) }
    Scaffold(
        Modifier.nestedScroll(bar.nestedScrollConnection),
        containerColor = c.surfaceContainer,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(if (first) "Connect to Rex" else "Settings") },
                navigationIcon = { if (!first) IconButton(onBack, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_back), "Back") } },
                scrollBehavior = bar,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.surfaceContainer, scrolledContainerColor = c.surfaceContainer),
            )
        },
    ) { pad ->
        if (first) { FirstRun(onServer, Modifier.padding(pad)); return@Scaffold }
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Section("Server")
            Row(0, 1, R.drawable.ic_server, "Rex server", server.substringAfter("://")) { editing = "server" }
            Section("Alerts")
            WatchRow(watching, onWatch)
            Section("New sessions")
            Row(0, 1, R.drawable.ic_folder, "Project folders", roots.joinToString(", ").ifEmpty { "None yet" }) { editing = "roots" }
            Section("About")
            Row(0, 2, R.drawable.ic_info, "Rex Watch", "Version $version. Talks only to your own server, over Tailscale.")
            Row(1, 2, R.drawable.ic_licence, "Font licences", "Google Sans Flex and Google Sans Code, SIL Open Font License") { editing = "licence" }
        }
    }
    when (editing) {
        "server" -> EditDialog("Rex server", server.substringAfter("://"), "Address", "The server's Tailscale address. Turn on the Tailscale app first.",
            valid = ::serverIsValid, single = true, uri = true, onDismiss = { editing = null }) { editing = null; onServer(it) }
        "roots" -> EditDialog("Project folders", roots.joinToString("\n"), "Folders", "One per line. Their subfolders are listed under New session.",
            valid = { true }, single = false, uri = false, onDismiss = { editing = null }) { editing = null; onRoots(it.lines().map(String::trim).filter(String::isNotEmpty)) }
        "licence" -> AlertDialog(
            onDismissRequest = { editing = null }, title = { Text("Font licences") },
            text = { Text(licence, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton({ editing = null }, ButtonDefaults.shapes()) { Text("Close") } },
        )
    }
}

@Composable
private fun FirstRun(onServer: (String) -> Unit, modifier: Modifier) {
    var server by remember { mutableStateOf("") }
    val ok = serverIsValid(server)
    Column(modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text("Rex Watch shows your agents and lets you answer them. It talks only to your own Rex server, through the Tailscale app.",
            Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(server, { server = it }, Modifier.fillMaxWidth().padding(top = 24.dp), label = { Text("Rex server") },
            placeholder = { Text("my-box.tailnet.ts.net") }, singleLine = true,
            supportingText = { Text("Its Tailscale address. Turn on the Tailscale app first.") },
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (ok) onServer(server) }))
        val tall = ButtonDefaults.MediumContainerHeight
        Button({ onServer(server) }, ButtonDefaults.shapesFor(tall), Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = tall), enabled = ok) { Text("Connect", style = ButtonDefaults.textStyleFor(tall)) }
    }
}

@Composable
private fun Section(title: String) =
    Text(title, Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)

/** A setting to tap, or, without [onClick], something only to read, which doesn't answer a tap. */
@Composable
private fun Row(index: Int, count: Int, icon: Int, title: String, detail: String, onClick: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    val shapes = ListItemDefaults.segmentedShapes(index, count)
    val modifier = Modifier.padding(bottom = ListItemDefaults.SegmentedGap)
    val colors = ListItemDefaults.segmentedColors(containerColor = c.surfaceBright, supportingContentColor = c.onSurfaceVariant)
    val leading = @Composable { Icon(painterResource(icon), null) }
    val supporting = @Composable { Text(detail, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    if (onClick == null) SegmentedListItem(shapes = shapes, modifier = modifier, colors = colors, leadingContent = leading, supportingContent = supporting) { Text(title) }
    else SegmentedListItem(onClick = onClick, shapes = shapes, modifier = modifier, colors = colors, leadingContent = leading, supportingContent = supporting) { Text(title) }
}

@Composable
private fun WatchRow(on: Boolean, flip: (Boolean) -> Unit) = SegmentedListItem(
    onClick = { flip(!on) },
    shapes = ListItemDefaults.segmentedShapes(0, 1),
    modifier = Modifier.padding(bottom = ListItemDefaults.SegmentedGap),
    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright, supportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
    leadingContent = { Icon(painterResource(R.drawable.ic_bell), null) },
    trailingContent = { Switch(on, onCheckedChange = flip) },
    supportingContent = { Text(if (on) "On, even with the screen off" else "Off") },
) { Text("When an agent needs you") }

@Composable
private fun EditDialog(title: String, initial: String, label: String, help: String, valid: (String) -> Boolean, single: Boolean, uri: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val ok = valid(value) && value.trim() != initial.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text(label) }, singleLine = single, minLines = if (single) 1 else 3,
                supportingText = { Text(help) },
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = if (uri) KeyboardType.Uri else KeyboardType.Text, imeAction = if (single) ImeAction.Done else ImeAction.Default),
                keyboardActions = KeyboardActions(onDone = { if (ok) onSave(value.trim()) }))
        },
        confirmButton = { TextButton({ onSave(value.trim()) }, ButtonDefaults.shapes(), enabled = ok) { Text("Save") } },
        dismissButton = { TextButton(onDismiss, ButtonDefaults.shapes()) { Text("Cancel") } },
    )
}
