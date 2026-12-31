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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.rahul.rexwatch.App
import dev.rahul.rexwatch.R
import dev.rahul.rexwatch.WatchService
import dev.rahul.rexwatch.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Instant

/** The sections of the home screen, most wanted first. Empty ones are left out. */
private enum class Group(val title: String) { NeedsYou("Needs you"), Working("Working"), Finished("Finished"), Quiet("Quiet") }

private fun groupOf(a: Activity) = when (a) {
    Activity.Blocked, Activity.Failed -> Group.NeedsYou
    Activity.Working -> Group.Working
    Activity.Finished -> Group.Finished
    Activity.Idle -> Group.Quiet
}

/** Short name of the server for the subtitle: `dev-box-rex.tail….ts.net` reads as `dev-box-rex`. */
fun serverName(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':').substringBefore('.')

@Composable
fun HomeScreen(app: App, rex: Rex, onNew: () -> Unit, onSettings: () -> Unit, onPorts: () -> Unit = {}, onOpen: (Pane) -> Unit) {
    val sessions by rex.sessions.collectAsStateWithLifecycle()
    val link by rex.link.collectAsStateWithLifecycle()
    val watching by app.watching.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var renaming by remember { mutableStateOf<Session?>(null) }
    var deleting by remember { mutableStateOf<Session?>(null) }
    val now by produceState(Instant.now()) { while (true) { delay(20_000); value = Instant.now() } }

    fun attempt(block: suspend () -> Unit) = scope.launch {
        try { block() } catch (e: IOException) { snack.showSnackbar(e.message ?: "That didn't work. Try again.") }
    }
    fun delete(s: Session) = attempt {
        rex.delete(s.id)
        if (snack.showSnackbar("Deleted ${s.label}", "Undo", withDismissAction = false, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) rex.undoClose()
    }

    HomeContent(
        server = serverName(rex.connection.baseUrl), link = link, sessions = sessions, watching = watching, now = now, snack = snack,
        onWatch = rememberWatchToggle(),
        onRetry = { rex.connection.retryNow() }, onNew = onNew, onSettings = onSettings, onPorts = onPorts, onOpen = onOpen,
        onRename = { renaming = it },
        // Asking first only when something is still running in it; otherwise Undo is enough.
        onDelete = { s -> if (s.panes.any { it.activity == Activity.Working || it.activity == Activity.Blocked }) deleting = s else delete(s) },
    )

    renaming?.let { s -> RenameDialog(s, onDismiss = { renaming = null }) { name -> renaming = null; attempt { rex.rename(s.id, name) } } }
    deleting?.let { s ->
        val live = s.panes.count { it.activity == Activity.Working || it.activity == Activity.Blocked }
        AlertDialog(
            onDismissRequest = { deleting = null },
            icon = { Icon(painterResource(R.drawable.ic_delete), null) },
            title = { Text("Delete ${s.label}?") },
            text = { Text("${if (live == 1) "An agent is" else "$live agents are"} still running in it and will be stopped. You can undo this for about a minute.") },
            confirmButton = { TextButton({ deleting = null; delete(s) }, ButtonDefaults.shapes()) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }, ButtonDefaults.shapes()) { Text("Cancel") } },
        )
    }
}

/** Turning alerts on asks for notifications, then to be left running with the screen off. */
@SuppressLint("BatteryLife") // Alerts must arrive with the screen off, which is the whole point of them.
@Composable
private fun rememberWatchToggle(): (Boolean) -> Unit {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) return@rememberLauncherForActivityResult
        WatchService.start(context)
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isIgnoringBatteryOptimizations(context.packageName)) {
            context.startActivity(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()))
        }
    }
    return { want -> if (want) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else WatchService.stop(context) }
}

@Composable
fun HomeContent(
    server: String,
    link: LinkState,
    sessions: List<Session>?,
    watching: Boolean,
    now: Instant,
    snack: SnackbarHostState = remember { SnackbarHostState() },
    onWatch: (Boolean) -> Unit = {},
    onRetry: () -> Unit = {},
    onNew: () -> Unit = {},
    onSettings: () -> Unit = {},
    onPorts: () -> Unit = {},
    onOpen: (Pane) -> Unit = {},
    onRename: (Session) -> Unit = {},
    onDelete: (Session) -> Unit = {},
) {
    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val list = rememberLazyListState()
    val online = link is LinkState.Online
    Scaffold(
        Modifier.nestedScroll(bar.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("Sessions") },
                subtitle = {
                    Text(when (link) {
                        LinkState.Online -> server
                        LinkState.Connecting -> "Connecting to $server…"
                        is LinkState.Offline -> "Offline"
                    }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                actions = {
                    IconButton(onPorts, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_ports), "Ports") }
                    IconButton(onSettings, IconButtonDefaults.shapes()) { Icon(painterResource(R.drawable.ic_settings), "Settings") }
                },
                scrollBehavior = bar,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
            )
        },
        floatingActionButton = {
            if (online) SmallExtendedFloatingActionButton(
                text = { Text("New session") }, icon = { Icon(painterResource(R.drawable.ic_add), null) },
                onClick = onNew, expanded = !list.canScrollBackward,
            )
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { pad ->
        if (sessions == null) {
            Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) {
                if (link is LinkState.Offline) Offline(server, link.reason, onRetry, Modifier.padding(16.dp)) else LoadingIndicator()
            }
            return@Scaffold
        }
        val groups = sessions.groupBy { groupOf(it.activity) }
        LazyColumn(
            Modifier.fillMaxSize(), list,
            contentPadding = PaddingValues(16.dp, pad.calculateTopPadding(), 16.dp, pad.calculateBottomPadding() + 104.dp),
        ) {
            if (link is LinkState.Offline) item(key = "offline") { Offline(server, link.reason, onRetry, Modifier.padding(top = 8.dp).animateItem()) }
            if (sessions.isEmpty()) item(key = "empty") { Empty(server, Modifier.animateItem()) }
            groups[Group.NeedsYou]?.let { section(Group.NeedsYou, it, now, onOpen, onRename, onDelete) }
            item(key = "watch") { WatchRow(watching, onWatch, Modifier.padding(top = 16.dp).animateItem()) }
            listOf(Group.Working, Group.Finished, Group.Quiet).forEach { g -> groups[g]?.let { section(g, it, now, onOpen, onRename, onDelete) } }
        }
    }
}

private fun LazyListScope.section(g: Group, sessions: List<Session>, now: Instant, onOpen: (Pane) -> Unit, onRename: (Session) -> Unit, onDelete: (Session) -> Unit) {
    item(key = g.name) { Header(g.title, Modifier.animateItem()) }
    itemsIndexed(sessions, key = { _, s -> s.id }) { i, s ->
        SessionRow(s, i, sessions.size, now, Modifier.animateItem().padding(bottom = ListItemDefaults.SegmentedGap), onOpen, { onRename(s) }, { onDelete(s) })
    }
}

@Composable
private fun Header(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)

@Composable
private fun SessionRow(s: Session, index: Int, count: Int, now: Instant, modifier: Modifier, onOpen: (Pane) -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val lead = s.leadPane
    val c = MaterialTheme.colorScheme
    // Everything that needs you shares one colour; the badge says whether it is a question or a failure.
    val urgent = s.activity == Activity.Blocked || s.activity == Activity.Failed
    val (container, ink) = if (urgent) c.tertiaryContainer to c.onTertiaryContainer else c.surfaceBright to c.onSurface
    val others = s.panes.size - 1
    Box(modifier) {
        SegmentedListItem(
            onClick = { lead?.let(onOpen) },
            shapes = ListItemDefaults.segmentedShapes(index, count),
            onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); menu = true },
            onLongClickLabel = "Rename or delete",
            colors = ListItemDefaults.segmentedColors(containerColor = container, contentColor = ink, supportingContentColor = if (urgent) ink else c.onSurfaceVariant, trailingContentColor = if (urgent) ink else c.onSurfaceVariant),
            leadingContent = { StatusMark(s.activity) },
            trailingContent = { since(lead?.status, now)?.let { Text(it, style = MaterialTheme.typography.labelMedium) } },
            supportingContent = {
                Column {
                    if (lead != null) Text(
                        headline(lead) + if (others > 0) " · $others more" else "",
                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = ink,
                    )
                    lead?.let(::detail)?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
            },
        ) { Text(s.label, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        GroupedMenu(menu, { menu = false }, listOf(MenuAction("Rename", R.drawable.ic_edit, onClick = onRename), MenuAction("Delete", R.drawable.ic_delete, onClick = onDelete)))
    }
}

@Composable
private fun WatchRow(on: Boolean, flip: (Boolean) -> Unit, modifier: Modifier = Modifier) = SegmentedListItem(
    onClick = { flip(!on) },
    shapes = ListItemDefaults.segmentedShapes(0, 1),
    modifier = modifier,
    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright, supportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant),
    leadingContent = { Icon(painterResource(R.drawable.ic_bell), null) },
    trailingContent = { Switch(on, onCheckedChange = flip) },
    supportingContent = { Text(if (on) "On, even with the screen off" else "Turn on before you head out") },
) { Text("Alerts when an agent needs you") }

@Composable
internal fun Offline(server: String, reason: String, onRetry: () -> Unit, modifier: Modifier = Modifier) = SegmentedListItem(
    onClick = onRetry,
    shapes = ListItemDefaults.segmentedShapes(0, 1),
    modifier = modifier,
    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
    leadingContent = { Icon(painterResource(R.drawable.ic_offline), null) },
    trailingContent = { TextButton(onRetry, ButtonDefaults.shapes()) { Text("Retry") } },
    supportingContent = { Text("Check that Tailscale is on. ${reason.replaceFirstChar { it.uppercase() }}", maxLines = 3, overflow = TextOverflow.Ellipsis) },
) { Text("Can't reach $server") }

@Composable
private fun Empty(server: String, modifier: Modifier = Modifier) = Column(modifier.fillMaxWidth().padding(top = 48.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Surface(Modifier.size(96.dp), MaterialShapes.Cookie9Sided.toShape(), MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_terminal), null, Modifier.size(40.dp)) }
    }
    Text("Nothing running on $server", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Text("Start Claude, Codex or pi in one of your projects with New session.", Modifier.padding(top = 8.dp).widthIn(max = 320.dp),
        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
internal fun RenameDialog(s: Session, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember(s.id) { mutableStateOf(s.label) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val ok = name.isNotBlank() && name.trim() != s.label
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename session") },
        text = {
            OutlinedTextField(name, { name = it.take(128) }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Name") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (ok) onRename(name.trim()) }))
        },
        confirmButton = { TextButton({ onRename(name.trim()) }, ButtonDefaults.shapes(), enabled = ok) { Text("Rename") } },
        dismissButton = { TextButton(onDismiss, ButtonDefaults.shapes()) { Text("Cancel") } },
    )
}
